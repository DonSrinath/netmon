package sg.netmon;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class ThroughputService {

    private static final Logger log = LoggerFactory.getLogger(ThroughputService.class);

    public record ThroughputResult(
            Double downMbps,
            Double idleMs,
            Double loadedMs,
            Double bloatMs,
            String grade,
            boolean ok,
            String error
    ) {}

    private final JdbcTemplate jdbc;
    private final NetmonProperties props;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private final AtomicBoolean running = new AtomicBoolean(false);

    public ThroughputService(JdbcTemplate jdbc, NetmonProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    @Scheduled(fixedDelayString = "${netmon.throughput.interval-ms:1800000}", initialDelay = 120_000)
    public void scheduledRun() {
        if (!props.getThroughput().isEnabled()) return;
        runNow();
    }

    public ThroughputResult runNow() {
        if (!running.compareAndSet(false, true)) {
            return new ThroughputResult(null, null, null, null, null, false, "throughput test already running");
        }
        try {
            String probeHost = props.getThroughput().getLatencyProbeHost();
            int probePort = props.getThroughput().getLatencyProbePort();

            // 1. Measure idle latency (5 samples)
            List<Double> idleSamples = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                Double ms = tcpPing(probeHost, probePort);
                if (ms != null) idleSamples.add(ms);
            }
            Double idleMs = median(idleSamples);

            // 2. Download payload while measuring loaded latency in parallel
            AtomicBoolean downloading = new AtomicBoolean(true);
            List<Double> loadedSamples = Collections.synchronizedList(new ArrayList<>());
            Thread loadProbe = Thread.ofVirtual().start(() -> {
                while (downloading.get()) {
                    Double ms = tcpPing(probeHost, probePort);
                    if (ms != null) loadedSamples.add(ms);
                    try { Thread.sleep(200); } catch (InterruptedException ignored) { break; }
                }
            });

            long totalBytes = 0;
            long t0 = System.nanoTime();
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(props.getThroughput().getDownloadUrl()))
                        .timeout(Duration.ofSeconds(30))
                        .GET()
                        .build();
                HttpResponse<InputStream> res = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
                if (res.statusCode() >= 400) {
                    throw new IllegalStateException("HTTP " + res.statusCode());
                }
                byte[] buf = new byte[65536];
                try (InputStream in = res.body()) {
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        totalBytes += n;
                    }
                }
            } finally {
                downloading.set(false);
                loadProbe.join(2000);
            }

            double seconds = (System.nanoTime() - t0) / 1_000_000_000.0;
            double downMbps = seconds > 0 ? (totalBytes * 8.0) / (seconds * 1_000_000.0) : 0.0;
            Double loadedMs = median(new ArrayList<>(loadedSamples));
            Double bloatMs = (idleMs != null && loadedMs != null) ? Math.max(0.0, loadedMs - idleMs) : null;
            String grade = gradeBufferbloat(bloatMs);

            ThroughputResult result = new ThroughputResult(downMbps, idleMs, loadedMs, bloatMs, grade, true, null);
            save(result);
            log.info("Throughput test complete: {} Mbps, idle={} ms, loaded={} ms, bloat={} ms ({})",
                    String.format("%.1f", downMbps),
                    idleMs != null ? String.format("%.1f", idleMs) : "n/a",
                    loadedMs != null ? String.format("%.1f", loadedMs) : "n/a",
                    bloatMs != null ? String.format("%.1f", bloatMs) : "n/a",
                    grade);
            return result;
        } catch (Exception e) {
            log.warn("Throughput test failed: {}", e.getMessage());
            ThroughputResult fail = new ThroughputResult(null, null, null, null, null, false, e.getMessage());
            save(fail);
            return fail;
        } finally {
            running.set(false);
        }
    }

    public List<Map<String, Object>> recent(int limit) {
        int safe = Math.max(1, Math.min(limit, 200));
        return jdbc.queryForList("""
                SELECT id, ts, down_mbps, idle_ms, loaded_ms, bloat_ms, grade, ok, error
                FROM throughput_runs
                ORDER BY ts DESC
                LIMIT ?
                """, safe);
    }

    private void save(ThroughputResult r) {
        jdbc.update("""
                INSERT INTO throughput_runs(down_mbps, idle_ms, loaded_ms, bloat_ms, grade, ok, error)
                VALUES (?,?,?,?,?,?,?)
                """, r.downMbps(), r.idleMs(), r.loadedMs(), r.bloatMs(), r.grade(), r.ok(), r.error());
    }

    private static Double tcpPing(String host, int port) {
        long t0 = System.nanoTime();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), 2000);
            return (System.nanoTime() - t0) / 1_000_000.0;
        } catch (Exception e) {
            return null;
        }
    }

    static Double median(List<Double> values) {
        if (values == null || values.isEmpty()) return null;
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int mid = sorted.size() / 2;
        return sorted.size() % 2 == 1
                ? sorted.get(mid)
                : (sorted.get(mid - 1) + sorted.get(mid)) / 2.0;
    }

    static String gradeBufferbloat(Double bloatMs) {
        if (bloatMs == null) return "N/A";
        if (bloatMs < 5.0) return "A+";
        if (bloatMs < 30.0) return "A";
        if (bloatMs < 60.0) return "B";
        if (bloatMs < 200.0) return "C";
        return "D";
    }
}


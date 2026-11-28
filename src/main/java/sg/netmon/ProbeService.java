package sg.netmon;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.net.*;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class ProbeService {

    private static final Logger log = LoggerFactory.getLogger(ProbeService.class);

    public record Sample(String kind, String target, Double ms, boolean ok) {}

    private static final Pattern PING_TIME = Pattern.compile("time\\s*[=<]\\s*([0-9]+(?:\\.[0-9]+)?)");

    private final JdbcTemplate jdbc;
    private final NetmonProperties props;
    private final GatewayDetector gatewayDetector;
    private final DiagnosisService diagnosisService;
    private final EventDetectorService eventDetector;
    private final NetmonMetrics metrics;
    private final InterfaceStatsService interfaceStats;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();

    private volatile String resolvedGateway;

    public ProbeService(JdbcTemplate jdbc,
                        NetmonProperties props,
                        GatewayDetector gatewayDetector,
                        DiagnosisService diagnosisService,
                        EventDetectorService eventDetector,
                        NetmonMetrics metrics,
                        InterfaceStatsService interfaceStats) {
        this.jdbc = jdbc;
        this.props = props;
        this.gatewayDetector = gatewayDetector;
        this.diagnosisService = diagnosisService;
        this.eventDetector = eventDetector;
        this.metrics = metrics;
        this.interfaceStats = interfaceStats;
    }

    @PostConstruct
    void init() {
        this.resolvedGateway = gatewayDetector.resolveGateway(props.getGateway(), props.getFallbackGateway());
    }

    @PreDestroy
    void shutdown() {
        pool.close();
    }

    public String getResolvedGateway() {
        return resolvedGateway;
    }

    @Scheduled(fixedDelayString = "${netmon.interval-ms:5000}")
    public void run() {
        String gw = resolvedGateway != null ? resolvedGateway : props.getFallbackGateway();

        List<CompletableFuture<Sample>> jobs = new ArrayList<>();
        jobs.add(async(() -> ping(gw)));
        props.getTcpTargets().forEach(t -> jobs.add(async(() -> tcp(t))));
        props.getDnsNames().forEach(n -> jobs.add(async(() -> dns(n))));
        props.getHttpTargets().forEach(u -> jobs.add(async(() -> httpGet(u))));

        List<Sample> results = jobs.stream().map(CompletableFuture::join).toList();
        results.forEach(metrics::recordSample);
        jdbc.batchUpdate(
                "INSERT INTO samples(kind,target,ms,ok) VALUES (?,?,?,?)",
                results,
                results.size(),
                (ps, s) -> {
                    ps.setString(1, s.kind());
                    ps.setString(2, s.target());
                    if (s.ms() != null) {
                        ps.setDouble(3, s.ms());
                    } else {
                        ps.setNull(3, java.sql.Types.DOUBLE);
                    }
                    ps.setBoolean(4, s.ok());
                }
        );

        try {
            interfaceStats.sampleAndRecord();
        } catch (Exception e) {
            log.debug("Interface counter sampling failed: {}", e.getMessage());
        }

        try {
            int eventWindow = Math.max(1, props.getEvents().getWindowMinutes());
            eventDetector.evaluateCycle(diagnosisService.queryStats(eventWindow));
        } catch (Exception e) {
            log.warn("Event detection cycle failed: {}", e.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "${netmon.retention-interval-ms:3600000}", initialDelay = 60_000)
    public void pruneOldSamples() {
        int days = props.getRetentionDays();
        if (days <= 0) return;
        int deleted = jdbc.update(
                "DELETE FROM samples WHERE ts < now() - make_interval(days => ?)",
                days
        );
        jdbc.update(
                "DELETE FROM interface_samples WHERE ts < now() - make_interval(days => ?)",
                days
        );
        if (deleted > 0) {
            log.info("Retention job pruned {} sample(s) older than {} day(s)", deleted, days);
        }
    }

    private CompletableFuture<Sample> async(java.util.function.Supplier<Sample> s) {
        return CompletableFuture.supplyAsync(s, pool);
    }

    private static double msSince(long t0) {
        return (System.nanoTime() - t0) / 1_000_000.0;
    }

    static Double parsePingMs(String output) {
        if (output == null) return null;
        Matcher m = PING_TIME.matcher(output);
        if (m.find()) {
            return Double.parseDouble(m.group(1));
        }
        return null;
    }

    Sample ping(String host) {
        try {
            Process p = new ProcessBuilder("ping", "-c", "1", host).redirectErrorStream(true).start();
            if (!p.waitFor(4, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return new Sample("gateway", host, null, false);
            }
            String out = new String(p.getInputStream().readAllBytes());
            Double ms = parsePingMs(out);
            if (p.exitValue() == 0 && ms != null) {
                return new Sample("gateway", host, ms, true);
            }
        } catch (Exception e) {
            log.debug("Ping to {} failed: {}", host, e.getMessage());
        }
        return new Sample("gateway", host, null, false);
    }

    Sample tcp(String hostPort) {
        String[] hp = hostPort.split(":");
        long t0 = System.nanoTime();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(hp[0], Integer.parseInt(hp[1])), 3000);
            return new Sample("tcp", hostPort, msSince(t0), true);
        } catch (Exception e) {
            return new Sample("tcp", hostPort, null, false);
        }
    }

    Sample dns(String name) {
        long t0 = System.nanoTime();
        try {
            InetAddress.getByName(name);
            return new Sample("dns", name, msSince(t0), true);
        } catch (Exception e) {
            return new Sample("dns", name, null, false);
        }
    }

    Sample httpGet(String url) {
        long t0 = System.nanoTime();
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(8)).GET().build();
            HttpResponse<Void> res = http.send(req, HttpResponse.BodyHandlers.discarding());
            return new Sample("http", url, msSince(t0), res.statusCode() < 400);
        } catch (Exception e) {
            return new Sample("http", url, null, false);
        }
    }
}

package sg.netmon;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class InterfaceStatsService {

    private static final Logger log = LoggerFactory.getLogger(InterfaceStatsService.class);
    private static final Pattern MAC_IFACE = Pattern.compile("(?m)^\\s*interface:\\s*(\\S+)\\s*$");
    private static final Pattern LINUX_IFACE = Pattern.compile("\\bdev\\s+(\\S+)");

    public record ByteCounters(String iface, long rxBytes, long txBytes) {}

    public record InterfaceRate(String iface, double rxMbps, double txMbps, boolean saturated) {}

    private final JdbcTemplate jdbc;
    private final NetmonProperties props;
    private final AtomicReference<Double> rxGauge = new AtomicReference<>(0.0);
    private final AtomicReference<Double> txGauge = new AtomicReference<>(0.0);

    private volatile String resolvedInterface;
    private volatile ByteCounters lastCounters;
    private volatile long lastNanoTime;
    private volatile InterfaceRate latestRate;

    public InterfaceStatsService(JdbcTemplate jdbc, NetmonProperties props, MeterRegistry registry) {
        this.jdbc = jdbc;
        this.props = props;
        if (registry != null) {
            Gauge.builder("netmon_iface_rx_mbps", rxGauge, AtomicReference::get)
                    .description("Host network interface receive throughput in Mbps")
                    .register(registry);
            Gauge.builder("netmon_iface_tx_mbps", txGauge, AtomicReference::get)
                    .description("Host network interface transmit throughput in Mbps")
                    .register(registry);
        }
    }

    @PostConstruct
    void init() {
        String configured = props.getInterfaces().getName();
        if (configured != null && !configured.isBlank() && !"auto".equalsIgnoreCase(configured.trim())) {
            this.resolvedInterface = configured.trim();
        } else {
            this.resolvedInterface = detectDefaultInterface().orElse(null);
        }
        if (this.resolvedInterface != null) {
            log.info("Monitoring host network interface: {}", this.resolvedInterface);
            this.lastCounters = readCounters(this.resolvedInterface).orElse(null);
            this.lastNanoTime = System.nanoTime();
        } else {
            log.warn("Could not detect default network interface for rx/tx counter monitoring");
        }
    }

    /** Samples rx/tx counters and persists Mbps delta since previous call. */
    public Optional<InterfaceRate> sampleAndRecord() {
        String iface = this.resolvedInterface;
        if (iface == null) return Optional.empty();

        Optional<ByteCounters> curOpt = readCounters(iface);
        long now = System.nanoTime();
        if (curOpt.isEmpty()) return Optional.empty();

        ByteCounters cur = curOpt.get();
        ByteCounters prev = this.lastCounters;
        long prevTime = this.lastNanoTime;
        this.lastCounters = cur;
        this.lastNanoTime = now;

        if (prev == null || now <= prevTime) return Optional.empty();

        double secs = (now - prevTime) / 1_000_000_000.0;
        long dRx = Math.max(0L, cur.rxBytes() - prev.rxBytes());
        long dTx = Math.max(0L, cur.txBytes() - prev.txBytes());
        double rxMbps = (dRx * 8.0) / (secs * 1_000_000.0);
        double txMbps = (dTx * 8.0) / (secs * 1_000_000.0);
        boolean saturated = (rxMbps + txMbps) >= props.getInterfaces().getSaturationMbps();

        InterfaceRate rate = new InterfaceRate(iface, rxMbps, txMbps, saturated);
        this.latestRate = rate;
        rxGauge.set(rxMbps);
        txGauge.set(txMbps);

        if (jdbc != null) {
            jdbc.update(
                    "INSERT INTO interface_samples(iface, rx_mbps, tx_mbps, saturated) VALUES (?,?,?,?)",
                    iface, rxMbps, txMbps, saturated
            );
        }
        return Optional.of(rate);
    }

    public InterfaceRate getLatestRate() {
        return latestRate;
    }

    public String getResolvedInterface() {
        return resolvedInterface;
    }

    public List<Map<String, Object>> recent(int minutes) {
        int safe = Math.max(1, Math.min(minutes, 1440));
        return jdbc.queryForList("""
                SELECT ts, iface, rx_mbps, tx_mbps, saturated
                FROM interface_samples
                WHERE ts > now() - make_interval(mins => ?)
                ORDER BY ts DESC
                LIMIT 500
                """, safe);
    }

    private Optional<String> detectDefaultInterface() {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("mac")) {
            String out = runCommand("route", "-n", "get", "default");
            Matcher m = MAC_IFACE.matcher(out);
            return m.find() ? Optional.of(m.group(1).trim()) : Optional.empty();
        }
        if (os.contains("linux")) {
            String out = runCommand("ip", "route", "show", "default");
            Matcher m = LINUX_IFACE.matcher(out);
            return m.find() ? Optional.of(m.group(1).trim()) : Optional.empty();
        }
        return Optional.empty();
    }

    private Optional<ByteCounters> readCounters(String iface) {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("mac")) {
            return parseMacNetstatIbn(runCommand("netstat", "-ibn"), iface);
        }
        if (os.contains("linux")) {
            try {
                return parseLinuxProcNetDev(Files.readString(Path.of("/proc/net/dev")), iface);
            } catch (Exception e) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    static Optional<ByteCounters> parseMacNetstatIbn(String output, String iface) {
        if (output == null || iface == null) return Optional.empty();
        for (String line : output.split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.startsWith(iface + " ")) continue;
            if (!trimmed.contains("<Link#")) continue;
            String[] parts = trimmed.split("\\s+");
            if (parts.length >= 9) {
                try {
                    long obytes = Long.parseLong(parts[parts.length - 2]);
                    long ibytes = Long.parseLong(parts[parts.length - 5]);
                    return Optional.of(new ByteCounters(iface, ibytes, obytes));
                } catch (NumberFormatException ignored) {}
            }
        }
        return Optional.empty();
    }

    static Optional<ByteCounters> parseLinuxProcNetDev(String content, String iface) {
        if (content == null || iface == null) return Optional.empty();
        for (String line : content.split("\\R")) {
            int colon = line.indexOf(':');
            if (colon < 0) continue;
            String name = line.substring(0, colon).trim();
            if (!name.equals(iface)) continue;
            String[] cols = line.substring(colon + 1).trim().split("\\s+");
            if (cols.length >= 9) {
                try {
                    long rx = Long.parseLong(cols[0]);
                    long tx = Long.parseLong(cols[8]);
                    return Optional.of(new ByteCounters(iface, rx, tx));
                } catch (NumberFormatException ignored) {}
            }
        }
        return Optional.empty();
    }

    private String runCommand(String... cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            if (!p.waitFor(3, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return "";
            }
            return p.exitValue() == 0 ? new String(p.getInputStream().readAllBytes()) : "";
        } catch (Exception e) {
            return "";
        }
    }
}


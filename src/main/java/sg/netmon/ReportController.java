package sg.netmon;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api")
public class ReportController {

    private final JdbcTemplate jdbc;
    private final DiagnosisService diagnosisService;
    private final EventRepository eventRepository;
    private final ProbeService probeService;
    private final DnsResolverService dnsResolverService;
    private final ThroughputService throughputService;
    private final WifiMetricsService wifiMetricsService;
    private final TracerouteService tracerouteService;
    private final InterfaceStatsService interfaceStatsService;
    private final RouterDeviceService routerDeviceService;
    private final AlertService alertService;
    private final NetmonProperties props;

    public ReportController(JdbcTemplate jdbc,
                            DiagnosisService diagnosisService,
                            EventRepository eventRepository,
                            ProbeService probeService,
                            DnsResolverService dnsResolverService,
                            ThroughputService throughputService,
                            WifiMetricsService wifiMetricsService,
                            TracerouteService tracerouteService,
                            InterfaceStatsService interfaceStatsService,
                            RouterDeviceService routerDeviceService,
                            AlertService alertService,
                            NetmonProperties props) {
        this.jdbc = jdbc;
        this.diagnosisService = diagnosisService;
        this.eventRepository = eventRepository;
        this.probeService = probeService;
        this.dnsResolverService = dnsResolverService;
        this.throughputService = throughputService;
        this.wifiMetricsService = wifiMetricsService;
        this.tracerouteService = tracerouteService;
        this.interfaceStatsService = interfaceStatsService;
        this.routerDeviceService = routerDeviceService;
        this.alertService = alertService;
        this.props = props;
    }

    /** Raw samples, newest first. */
    @GetMapping("/samples")
    public List<Map<String, Object>> samples(@RequestParam(defaultValue = "15") int minutes,
                                             @RequestParam(required = false) String kind) {
        int safeMinutes = clampMinutes(minutes);
        String sql = "SELECT ts,kind,target,ms,ok FROM samples WHERE ts > now() - make_interval(mins => ?)"
                + (kind != null && !kind.isBlank() ? " AND kind = ?" : "")
                + " ORDER BY ts DESC LIMIT 5000";
        return (kind != null && !kind.isBlank())
                ? jdbc.queryForList(sql, safeMinutes, kind)
                : jdbc.queryForList(sql, safeMinutes);
    }

    /** Verdict: which layer is the problem. */
    @GetMapping("/diagnose")
    public Map<String, Object> diagnose(@RequestParam(defaultValue = "15") int minutes) {
        DiagnosisService.Diagnosis d = diagnosisService.diagnose(minutes);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("windowMinutes", d.windowMinutes());
        out.put("verdict", d.verdict());
        out.put("findings", d.findings());
        out.put("stats", d.stats());
        out.put("gateway", probeService.getResolvedGateway());
        out.put("thresholds", props.getThresholds());
        return out;
    }

    /** Bucketed time-series for dashboard charts (latency, loss%, jitter). */
    @GetMapping("/timeseries")
    public Map<String, Object> timeseries(@RequestParam(defaultValue = "15") int minutes) {
        int safeMinutes = clampMinutes(minutes);
        int bucketSeconds = safeMinutes <= 15 ? 10 : (safeMinutes <= 60 ? 30 : 300);

        List<Map<String, Object>> series = jdbc.queryForList("""
                WITH windowed AS (
                  SELECT ts, kind, target, ms, ok,
                         to_timestamp(floor(extract(epoch FROM ts) / ?) * ?) AS bucket
                  FROM samples
                  WHERE ts > now() - make_interval(mins => ?)
                ),
                diffs AS (
                  SELECT bucket, kind,
                         abs(ms - lag(ms) OVER (PARTITION BY kind, target ORDER BY ts)) AS diff
                  FROM windowed
                  WHERE ok AND ms IS NOT NULL
                ),
                jitter_bucket AS (
                  SELECT bucket, kind, avg(diff) AS jitter
                  FROM diffs
                  WHERE diff IS NOT NULL
                  GROUP BY bucket, kind
                )
                SELECT w.bucket AS ts,
                       w.kind,
                       percentile_cont(0.5)  WITHIN GROUP (ORDER BY w.ms) FILTER (WHERE w.ok) AS p50,
                       percentile_cont(0.95) WITHIN GROUP (ORDER BY w.ms) FILTER (WHERE w.ok) AS p95,
                       j.jitter AS jitter,
                       100.0 * count(*) FILTER (WHERE NOT w.ok) / count(*) AS loss_pct,
                       count(*) AS n
                FROM windowed w
                LEFT JOIN jitter_bucket j ON j.bucket = w.bucket AND j.kind = w.kind
                GROUP BY w.bucket, w.kind, j.jitter
                ORDER BY w.bucket ASC, w.kind ASC
                """, bucketSeconds, bucketSeconds, safeMinutes);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("windowMinutes", safeMinutes);
        out.put("bucketSeconds", bucketSeconds);
        out.put("series", series);
        return out;
    }

    /** Recent slowdown events, newest first. */
    @GetMapping("/events")
    public List<Map<String, Object>> events(@RequestParam(defaultValue = "50") int limit) {
        return eventRepository.findRecent(limit);
    }

    /** Compare system DNS resolver vs direct UDP queries to 1.1.1.1, 8.8.8.8, etc. */
    @GetMapping("/dns-compare")
    public DnsResolverService.ComparisonReport dnsCompare(@RequestParam(defaultValue = "google.com") String domain) {
        return dnsResolverService.compare(domain);
    }

    /** Recent throughput & bufferbloat test runs. */
    @GetMapping("/throughput")
    public List<Map<String, Object>> throughput(@RequestParam(defaultValue = "20") int limit) {
        return throughputService.recent(limit);
    }

    /** Trigger an on-demand download speed & bufferbloat check. */
    @PostMapping("/throughput/run")
    public ThroughputService.ThroughputResult runThroughput() {
        return throughputService.runNow();
    }

    /** Current host Wi-Fi metrics (RSSI, noise, channel, link rate) if on Wi-Fi. */
    @GetMapping("/wifi")
    public WifiMetricsService.WifiMetrics wifi() {
        return wifiMetricsService.collect();
    }

    /** On-demand traceroute with per-hop latency and loss. */
    @GetMapping("/traceroute")
    public TracerouteService.TraceResult traceroute(@RequestParam(defaultValue = "1.1.1.1") String target) {
        return tracerouteService.trace(target);
    }

    /** Host network interface rx/tx throughput counters and saturation status. */
    @GetMapping("/interfaces")
    public Map<String, Object> interfaces(@RequestParam(defaultValue = "15") int minutes) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("interface", interfaceStatsService.getResolvedInterface());
        out.put("latest", interfaceStatsService.getLatestRate());
        out.put("saturationThresholdMbps", props.getInterfaces().getSaturationMbps());
        out.put("samples", interfaceStatsService.recent(minutes));
        return out;
    }

    /** LAN devices and per-device traffic (from Linksys JNAP, router API, SNMP, or ARP fallback). */
    @GetMapping("/devices")
    public RouterDeviceService.DevicesReport devices() {
        return routerDeviceService.getDevices();
    }

    /** Router WAN status (from Linksys JNAP when configured). */
    @GetMapping("/router/wan")
    public RouterDeviceService.WanStatus routerWan() {
        return routerDeviceService.getWanStatus();
    }

    /** Send a test notification to configured alert channels (Telegram / webhook). */
    @PostMapping("/alerts/test")
    public Map<String, Object> testAlert() {
        return alertService.sendTestAlert();
    }

    private static int clampMinutes(int minutes) {
        return Math.max(1, Math.min(minutes, 10_080));
    }
}

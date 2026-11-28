package sg.netmon;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
public class DiagnosisService {

    public record Stat(String kind, Double p50, Double p95, Double jitter, double lossPct, long n) {}

    public record Diagnosis(int windowMinutes, String verdict, List<String> findings, List<Stat> stats) {}

    private final JdbcTemplate jdbc;
    private final NetmonProperties props;

    public DiagnosisService(JdbcTemplate jdbc, NetmonProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    public Diagnosis diagnose(int minutes) {
        int safeMinutes = Math.max(1, Math.min(minutes, 10_080));
        List<Stat> stats = queryStats(safeMinutes);
        return evaluate(safeMinutes, stats);
    }

    public List<Stat> queryStats(int minutes) {
        return jdbc.query("""
                WITH windowed AS (
                  SELECT kind, target, ms, ok, ts
                  FROM samples
                  WHERE ts > now() - make_interval(mins => ?)
                ),
                diffs AS (
                  SELECT kind,
                         abs(ms - lag(ms) OVER (PARTITION BY kind, target ORDER BY ts)) AS diff
                  FROM windowed
                  WHERE ok AND ms IS NOT NULL
                ),
                jitter_by_kind AS (
                  SELECT kind, avg(diff) AS jitter
                  FROM diffs
                  WHERE diff IS NOT NULL
                  GROUP BY kind
                )
                SELECT w.kind,
                       percentile_cont(0.5)  WITHIN GROUP (ORDER BY w.ms) FILTER (WHERE w.ok) AS p50,
                       percentile_cont(0.95) WITHIN GROUP (ORDER BY w.ms) FILTER (WHERE w.ok) AS p95,
                       j.jitter AS jitter,
                       100.0 * count(*) FILTER (WHERE NOT w.ok) / count(*) AS loss,
                       count(*) AS n
                FROM windowed w
                LEFT JOIN jitter_by_kind j ON j.kind = w.kind
                GROUP BY w.kind, j.jitter
                ORDER BY w.kind
                """, (rs, i) -> new Stat(
                rs.getString("kind"),
                (Double) rs.getObject("p50"),
                (Double) rs.getObject("p95"),
                (Double) rs.getObject("jitter"),
                rs.getDouble("loss"),
                rs.getLong("n")
        ), minutes);
    }

    public Diagnosis evaluate(int windowMinutes, List<Stat> stats) {
        Map<String, Stat> by = new HashMap<>();
        stats.forEach(s -> by.put(s.kind(), s));

        NetmonProperties.Thresholds t = props.getThresholds();
        List<String> findings = new ArrayList<>();
        String verdict;

        Stat gw = by.get("gateway"), tcp = by.get("tcp"), dns = by.get("dns"), http = by.get("http");

        if (stats.isEmpty()) {
            verdict = "NO_DATA";
        } else if (isBad(gw, t.getGateway())) {
            verdict = "LOCAL_NETWORK";
            findings.add("Router/Wi-Fi hop is slow or dropping packets. Check Wi-Fi signal/channel, cable, switch, router CPU, or a device saturating the LAN.");
        } else if (isBad(tcp, t.getTcp())) {
            verdict = "ISP_OR_UPSTREAM";
            findings.add("LAN is fine but raw internet connects (1.1.1.1 / 8.8.8.8) are slow or failing. Likely ISP/line congestion or outage.");
        } else if (isBad(dns, t.getDns())) {
            verdict = "DNS";
            findings.add("Internet is reachable but name lookups are slow. Switch resolver (1.1.1.1 / 8.8.8.8) or check your local DNS (Pi-hole/router).");
        } else if (isBad(http, t.getHttp())) {
            verdict = "BANDWIDTH_OR_REMOTE";
            findings.add("Latency and DNS are fine but HTTP fetches are slow. Likely bandwidth saturation (big download/upload/backup) or remote-server/routing issue.");
        } else {
            verdict = "HEALTHY";
        }

        return new Diagnosis(windowMinutes, verdict, findings, stats);
    }

    public static boolean isBad(Stat s, NetmonProperties.LayerThreshold threshold) {
        if (s == null || threshold == null) return false;
        return s.lossPct() > threshold.getLossPct()
                || (s.p95() != null && s.p95() > threshold.getP95Ms());
    }
}


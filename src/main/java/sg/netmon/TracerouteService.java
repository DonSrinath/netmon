package sg.netmon;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class TracerouteService {

    public record Hop(int hop, String host, Double avgMs, double lossPct, int probes) {}

    public record TraceResult(String target, List<Hop> hops, Integer failingHop, String raw, String error) {}

    private static final Pattern HOP_LINE = Pattern.compile("^\\s*(\\d+)\\s+(.*)$");
    private static final Pattern IP_TOKEN = Pattern.compile("\\b(\\d{1,3}(?:\\.\\d{1,3}){3})\\b");
    private static final Pattern MS_TOKEN = Pattern.compile("([0-9]+(?:\\.[0-9]+)?)\\s*ms");
    private static final Pattern VALID_TARGET = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9.:-]{0,252}$");

    static boolean isValidTarget(String target) {
        return target != null && VALID_TARGET.matcher(target.trim()).matches();
    }

    public TraceResult trace(String target) {
        if (!isValidTarget(target)) {
            return new TraceResult(target, List.of(), null, null, "invalid target host");
        }
        String safeTarget = target.trim();
        try {
            Process p = new ProcessBuilder("traceroute", "-n", "-m", "12", "-w", "1", "-q", "3", safeTarget)
                    .redirectErrorStream(true)
                    .start();
            if (!p.waitFor(20, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return new TraceResult(safeTarget, List.of(), null, null, "traceroute timed out");
            }
            String out = new String(p.getInputStream().readAllBytes()).trim();
            return parse(safeTarget, out);
        } catch (Exception e) {
            return new TraceResult(safeTarget, List.of(), null, null, "traceroute unavailable: " + e.getMessage());
        }
    }

    static TraceResult parse(String target, String output) {
        if (output == null || output.isBlank()) {
            return new TraceResult(target, List.of(), null, output, "empty output");
        }
        List<Hop> hops = new ArrayList<>();
        for (String line : output.split("\\R")) {
            Matcher m = HOP_LINE.matcher(line);
            if (!m.matches()) continue;
            int hopNum = Integer.parseInt(m.group(1));
            String rest = m.group(2).trim();

            Matcher ipMatcher = IP_TOKEN.matcher(rest);
            String host = ipMatcher.find() ? ipMatcher.group(1) : "*";

            List<Double> rtts = new ArrayList<>();
            Matcher msMatcher = MS_TOKEN.matcher(rest);
            while (msMatcher.find()) {
                rtts.add(Double.parseDouble(msMatcher.group(1)));
            }

            int stars = 0;
            for (String tok : rest.split("\\s+")) {
                if ("*".equals(tok)) stars++;
            }
            int probes = rtts.size() + stars;
            if (probes == 0) probes = 3;

            double lossPct = 100.0 * stars / probes;
            Double avgMs = rtts.isEmpty() ? null : rtts.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
            hops.add(new Hop(hopNum, host, avgMs, lossPct, probes));
        }

        Integer failingHop = detectFailingHop(hops);
        return new TraceResult(target, hops, failingHop, output, null);
    }

    private static Integer detectFailingHop(List<Hop> hops) {
        Double prevAvg = null;
        for (Hop h : hops) {
            if (h.lossPct() >= 50.0) {
                return h.hop();
            }
            if (h.avgMs() != null && prevAvg != null && (h.avgMs() - prevAvg) > 80.0) {
                return h.hop();
            }
            if (h.avgMs() != null) {
                prevAvg = h.avgMs();
            }
        }
        return null;
    }
}


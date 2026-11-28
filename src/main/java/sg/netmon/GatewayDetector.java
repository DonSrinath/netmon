package sg.netmon;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class GatewayDetector {

    private static final Logger log = LoggerFactory.getLogger(GatewayDetector.class);
    private static final Pattern MAC_GATEWAY = Pattern.compile("(?m)^\\s*gateway:\\s*(\\S+)\\s*$");
    private static final Pattern LINUX_GATEWAY = Pattern.compile("\\bdefault\\s+via\\s+(\\S+)");

    public String resolveGateway(String configured, String fallback) {
        if (configured != null && !configured.isBlank() && !"auto".equalsIgnoreCase(configured.trim())) {
            log.info("Using configured gateway: {}", configured.trim());
            return configured.trim();
        }
        Optional<String> detected = detect();
        if (detected.isPresent()) {
            log.info("Auto-detected default gateway: {}", detected.get());
            return detected.get();
        }
        log.warn("Could not auto-detect default gateway; falling back to {}", fallback);
        return fallback;
    }

    public Optional<String> detect() {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("mac")) {
            return runAndParse(new String[]{"route", "-n", "get", "default"}, GatewayDetector::parseMacRouteOutput);
        }
        if (os.contains("linux")) {
            return runAndParse(new String[]{"ip", "route", "show", "default"}, GatewayDetector::parseLinuxRouteOutput);
        }
        return Optional.empty();
    }

    private Optional<String> runAndParse(String[] cmd, java.util.function.Function<String, Optional<String>> parser) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            if (!p.waitFor(3, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return Optional.empty();
            }
            String out = new String(p.getInputStream().readAllBytes());
            if (p.exitValue() == 0) {
                return parser.apply(out);
            }
        } catch (Exception e) {
            log.debug("Gateway detection command {} failed: {}", String.join(" ", cmd), e.getMessage());
        }
        return Optional.empty();
    }

    static Optional<String> parseMacRouteOutput(String output) {
        if (output == null) return Optional.empty();
        Matcher m = MAC_GATEWAY.matcher(output);
        if (m.find()) {
            String gw = m.group(1).trim();
            if (!gw.isEmpty() && !gw.startsWith("link#")) {
                return Optional.of(gw);
            }
        }
        return Optional.empty();
    }

    static Optional<String> parseLinuxRouteOutput(String output) {
        if (output == null) return Optional.empty();
        Matcher m = LINUX_GATEWAY.matcher(output);
        if (m.find()) {
            return Optional.of(m.group(1).trim());
        }
        return Optional.empty();
    }
}


package sg.netmon;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class RouterDeviceService {

    private static final Logger log = LoggerFactory.getLogger(RouterDeviceService.class);
    private static final Pattern ARP_LINE = Pattern.compile("^\\s*(\\S+)\\s+\\(([^)]+)\\)\\s+at\\s+(\\S+)");

    public record DeviceTraffic(
            String ip,
            String mac,
            String name,
            Double rxMbps,
            Double txMbps,
            String connectionType,
            Integer signalDbm
    ) {
        public DeviceTraffic(String ip, String mac, String name, Double rxMbps, Double txMbps) {
            this(ip, mac, name, rxMbps, txMbps, null, null);
        }

        public double totalMbps() {
            return (rxMbps != null ? rxMbps : 0.0) + (txMbps != null ? txMbps : 0.0);
        }
    }

    public record DevicesReport(String source, List<DeviceTraffic> devices, DeviceTraffic topTalker) {}

    public record WanStatus(
            boolean available,
            String status,
            String ipAddress,
            String gateway,
            List<String> dnsServers,
            Long uptimeSeconds
    ) {
        public static WanStatus unavailable() {
            return new WanStatus(false, null, null, null, List.of(), null);
        }
    }

    private final NetmonProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

    public RouterDeviceService(NetmonProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
    }

    public DevicesReport getDevices() {
        NetmonProperties.Router cfg = props.getRouter();

        if (isJnapConfigured(cfg)) {
            List<DeviceTraffic> fromJnap = fetchFromLinksysJnap(
                    cfg.getJnapUrl().trim(),
                    cfg.getJnapUsername(),
                    cfg.getJnapPassword()
            );
            if (!fromJnap.isEmpty()) {
                return buildReport("linksys-jnap", fromJnap);
            }
        }

        if (cfg.getApiUrl() != null && !cfg.getApiUrl().isBlank()) {
            List<DeviceTraffic> fromApi = fetchFromRouterApi(cfg.getApiUrl().trim(), cfg.getApiToken());
            if (!fromApi.isEmpty()) {
                return buildReport("router-api", fromApi);
            }
        }

        if (cfg.getSnmpHost() != null && !cfg.getSnmpHost().isBlank()) {
            List<DeviceTraffic> fromSnmp = fetchFromSnmp(cfg.getSnmpHost().trim(), cfg.getSnmpCommunity());
            if (!fromSnmp.isEmpty()) {
                return buildReport("snmp", fromSnmp);
            }
        }

        List<DeviceTraffic> fromArp = parseArpTable(runCommand("arp", "-an"));
        return buildReport("arp", fromArp);
    }

    public WanStatus getWanStatus() {
        NetmonProperties.Router cfg = props.getRouter();
        if (!isJnapConfigured(cfg)) return WanStatus.unavailable();

        try {
            String body = postJnap(
                    cfg.getJnapUrl().trim(),
                    "http://linksys.com/jnap/router/GetWANStatus3",
                    "{}",
                    cfg.getJnapUsername(),
                    cfg.getJnapPassword()
            );
            if (body == null) return WanStatus.unavailable();
            JsonNode root = mapper.readTree(body);
            if (!"OK".equals(root.path("result").asText())) return WanStatus.unavailable();
            JsonNode out = root.path("output");
            JsonNode conn = out.path("wanConnection");
            List<String> dns = new ArrayList<>();
            for (String k : List.of("dnsServer1", "dnsServer2", "dnsServer3")) {
                String val = conn.path(k).asText("");
                if (!val.isBlank()) dns.add(val);
            }
            Long uptime = out.has("wanStatus") && conn.has("ipAddress")
                    ? (out.has("wanConnection") && out.path("wanConnection").has("uptime")
                        ? out.path("wanConnection").path("uptime").asLong() : null)
                    : null;
            return new WanStatus(
                    true,
                    out.path("wanStatus").asText(null),
                    conn.path("ipAddress").asText(null),
                    conn.path("gateway").asText(null),
                    dns,
                    uptime
            );
        } catch (Exception e) {
            log.debug("JNAP GetWANStatus3 failed: {}", e.getMessage());
            return WanStatus.unavailable();
        }
    }

    public Optional<DeviceTraffic> getTopTalker() {
        DevicesReport report = getDevices();
        return Optional.ofNullable(report.topTalker());
    }

    private static boolean isJnapConfigured(NetmonProperties.Router cfg) {
        return cfg != null
                && cfg.getJnapUrl() != null && !cfg.getJnapUrl().isBlank()
                && cfg.getJnapPassword() != null && !cfg.getJnapPassword().isBlank();
    }

    private List<DeviceTraffic> fetchFromLinksysJnap(String url, String username, String password) {
        String txBody = """
                [
                  {"action": "http://linksys.com/jnap/devicelist/GetDevices3", "request": {}},
                  {"action": "http://linksys.com/jnap/networkconnections/GetNetworkConnections2", "request": {}}
                ]
                """;
        String resp = postJnap(url, "http://linksys.com/jnap/core/Transaction", txBody, username, password);
        if (resp == null) return List.of();
        return parseJnapTransaction(resp, mapper);
    }

    private String postJnap(String url, String action, String body, String username, String password) {
        try {
            String user = (username == null || username.isBlank()) ? "admin" : username.trim();
            String encoded = Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .header("X-JNAP-Action", action)
                    .header("X-JNAP-Authorization", "Basic " + encoded)
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() < 300) {
                return res.body();
            }
            log.warn("Linksys JNAP {} returned HTTP {}", action, res.statusCode());
        } catch (Exception e) {
            log.warn("Linksys JNAP {} failed: {}", action, e.getMessage());
        }
        return null;
    }

    static List<DeviceTraffic> parseJnapTransaction(String json, ObjectMapper mapper) {
        try {
            JsonNode root = mapper.readTree(json);
            if (!"OK".equals(root.path("result").asText())) return List.of();
            JsonNode responses = root.path("responses");
            if (!responses.isArray() || responses.isEmpty()) return List.of();

            // Map MAC -> wireless signal & connection type from GetNetworkConnections2
            Map<String, Integer> signalByMac = new HashMap<>();
            Map<String, String> connTypeByMac = new HashMap<>();
            if (responses.size() > 1 && "OK".equals(responses.get(1).path("result").asText())) {
                for (JsonNode c : responses.get(1).path("output").path("connections")) {
                    String mac = c.path("macAddress").asText("").toLowerCase();
                    if (mac.isEmpty()) continue;
                    JsonNode wireless = c.path("wireless");
                    if (!wireless.isMissingNode() && !wireless.isNull()) {
                        String band = wireless.path("band").asText("");
                        connTypeByMac.put(mac, band.isBlank() ? "Wireless" : "Wi-Fi " + band);
                        if (wireless.has("signalDecibels")) {
                            signalByMac.put(mac, wireless.path("signalDecibels").asInt());
                        }
                    } else {
                        connTypeByMac.put(mac, "Ethernet");
                    }
                }
            }

            // Parse active devices from GetDevices3
            List<DeviceTraffic> out = new ArrayList<>();
            JsonNode devResp = responses.get(0);
            if (!"OK".equals(devResp.path("result").asText())) return List.of();
            for (JsonNode d : devResp.path("output").path("devices")) {
                if (d.path("isAuthority").asBoolean(false)) continue;
                JsonNode conns = d.path("connections");
                if (!conns.isArray() || conns.isEmpty()) continue;

                JsonNode active = conns.get(0);
                String ip = active.path("ipAddress").asText("");
                String mac = active.path("macAddress").asText("");
                if (ip.isBlank() && mac.isBlank()) continue;

                String name = d.path("friendlyName").asText("");
                if (name.isBlank()) {
                    for (JsonNode p : d.path("properties")) {
                        if ("userDeviceName".equals(p.path("name").asText())) {
                            name = p.path("value").asText("");
                            break;
                        }
                    }
                }
                if (name.isBlank()) name = null;

                String macKey = mac.toLowerCase();
                String connType = connTypeByMac.getOrDefault(macKey, null);
                Integer signal = signalByMac.getOrDefault(macKey, null);
                out.add(new DeviceTraffic(ip, mac, name, null, null, connType, signal));
            }
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    private DevicesReport buildReport(String source, List<DeviceTraffic> devices) {
        List<DeviceTraffic> sorted = devices.stream()
                .sorted(Comparator.comparingDouble(DeviceTraffic::totalMbps).reversed())
                .toList();
        DeviceTraffic top = sorted.stream()
                .filter(d -> d.totalMbps() > 0.0)
                .findFirst()
                .orElse(null);
        return new DevicesReport(source, sorted, top);
    }

    private List<DeviceTraffic> fetchFromRouterApi(String url, String token) {
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(5))
                    .GET();
            if (token != null && !token.isBlank()) {
                b.header("Authorization", "Bearer " + token.trim());
            }
            HttpResponse<String> res = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() < 300) {
                return mapper.readValue(res.body(), new TypeReference<>() {});
            }
        } catch (Exception e) {
            log.debug("Router API fetch failed: {}", e.getMessage());
        }
        return List.of();
    }

    private List<DeviceTraffic> fetchFromSnmp(String host, String community) {
        String comm = (community == null || community.isBlank()) ? "public" : community.trim();
        String out = runCommand("snmpwalk", "-v2c", "-c", comm, "-Ovq", host, "IP-MIB::ipNetToMediaPhysAddress");
        if (out.isBlank()) return List.of();
        List<DeviceTraffic> list = new ArrayList<>();
        int idx = 1;
        for (String line : out.split("\\R")) {
            String mac = line.trim();
            if (!mac.isEmpty()) {
                list.add(new DeviceTraffic("snmp-" + idx++, mac, null, null, null));
            }
        }
        return list;
    }

    static List<DeviceTraffic> parseArpTable(String output) {
        if (output == null || output.isBlank()) return List.of();
        List<DeviceTraffic> devices = new ArrayList<>();
        for (String line : output.split("\\R")) {
            Matcher m = ARP_LINE.matcher(line);
            if (!m.find()) continue;
            String host = m.group(1);
            String ip = m.group(2);
            String mac = m.group(3);
            if ("(incomplete)".equalsIgnoreCase(mac) || "ff:ff:ff:ff:ff:ff".equalsIgnoreCase(mac)) continue;
            if (ip.startsWith("224.") || ip.startsWith("239.") || ip.endsWith(".255")) continue;
            String name = "?".equals(host) ? null : host;
            devices.add(new DeviceTraffic(ip, mac, name, null, null));
        }
        return devices;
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

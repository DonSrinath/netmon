package sg.netmon;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "netmon")
public class NetmonProperties {

    private long intervalMs = 5000;
    private String gateway = "auto";
    private String fallbackGateway = "192.168.1.1";
    private List<String> tcpTargets = List.of("1.1.1.1:443", "8.8.8.8:443");
    private List<String> dnsNames = List.of("google.com", "cloudflare.com", "wikipedia.org");
    private List<String> dnsResolvers = List.of("1.1.1.1", "8.8.8.8");
    private List<String> httpTargets = List.of(
            "https://www.gstatic.com/generate_204",
            "https://www.cloudflare.com/cdn-cgi/trace"
    );
    private int retentionDays = 30;
    private long retentionIntervalMs = 3_600_000;
    private Thresholds thresholds = new Thresholds();
    private Events events = new Events();
    private Throughput throughput = new Throughput();
    private Alerts alerts = new Alerts();
    private Interfaces interfaces = new Interfaces();
    private Router router = new Router();

    public long getIntervalMs() { return intervalMs; }
    public void setIntervalMs(long intervalMs) { this.intervalMs = intervalMs; }

    public String getGateway() { return gateway; }
    public void setGateway(String gateway) { this.gateway = gateway; }

    public String getFallbackGateway() { return fallbackGateway; }
    public void setFallbackGateway(String fallbackGateway) { this.fallbackGateway = fallbackGateway; }

    public List<String> getTcpTargets() { return tcpTargets; }
    public void setTcpTargets(List<String> tcpTargets) { this.tcpTargets = tcpTargets; }

    public List<String> getDnsNames() { return dnsNames; }
    public void setDnsNames(List<String> dnsNames) { this.dnsNames = dnsNames; }

    public List<String> getDnsResolvers() { return dnsResolvers; }
    public void setDnsResolvers(List<String> dnsResolvers) { this.dnsResolvers = dnsResolvers; }

    public List<String> getHttpTargets() { return httpTargets; }
    public void setHttpTargets(List<String> httpTargets) { this.httpTargets = httpTargets; }

    public int getRetentionDays() { return retentionDays; }
    public void setRetentionDays(int retentionDays) { this.retentionDays = retentionDays; }

    public long getRetentionIntervalMs() { return retentionIntervalMs; }
    public void setRetentionIntervalMs(long retentionIntervalMs) { this.retentionIntervalMs = retentionIntervalMs; }

    public Thresholds getThresholds() { return thresholds; }
    public void setThresholds(Thresholds thresholds) { this.thresholds = thresholds; }

    public Events getEvents() { return events; }
    public void setEvents(Events events) { this.events = events; }

    public Throughput getThroughput() { return throughput; }
    public void setThroughput(Throughput throughput) { this.throughput = throughput; }

    public Alerts getAlerts() { return alerts; }
    public void setAlerts(Alerts alerts) { this.alerts = alerts; }

    public Interfaces getInterfaces() { return interfaces; }
    public void setInterfaces(Interfaces interfaces) { this.interfaces = interfaces; }

    public Router getRouter() { return router; }
    public void setRouter(Router router) { this.router = router; }

    public static class Thresholds {
        private LayerThreshold gateway = new LayerThreshold(30, 2);
        private LayerThreshold tcp = new LayerThreshold(120, 5);
        private LayerThreshold dns = new LayerThreshold(150, 5);
        private LayerThreshold http = new LayerThreshold(1200, 5);

        public LayerThreshold getGateway() { return gateway; }
        public void setGateway(LayerThreshold gateway) { this.gateway = gateway; }

        public LayerThreshold getTcp() { return tcp; }
        public void setTcp(LayerThreshold tcp) { this.tcp = tcp; }

        public LayerThreshold getDns() { return dns; }
        public void setDns(LayerThreshold dns) { this.dns = dns; }

        public LayerThreshold getHttp() { return http; }
        public void setHttp(LayerThreshold http) { this.http = http; }
    }

    public static class LayerThreshold {
        private double p95Ms;
        private double lossPct;

        public LayerThreshold() {}

        public LayerThreshold(double p95Ms, double lossPct) {
            this.p95Ms = p95Ms;
            this.lossPct = lossPct;
        }

        public double getP95Ms() { return p95Ms; }
        public void setP95Ms(double p95Ms) { this.p95Ms = p95Ms; }

        public double getLossPct() { return lossPct; }
        public void setLossPct(double lossPct) { this.lossPct = lossPct; }
    }

    public static class Events {
        private int openConsecutive = 3;
        private int closeConsecutive = 3;
        private int windowMinutes = 2;
        private boolean tracerouteEnabled = true;
        private String tracerouteTarget = "1.1.1.1";

        public int getOpenConsecutive() { return openConsecutive; }
        public void setOpenConsecutive(int openConsecutive) { this.openConsecutive = openConsecutive; }

        public int getCloseConsecutive() { return closeConsecutive; }
        public void setCloseConsecutive(int closeConsecutive) { this.closeConsecutive = closeConsecutive; }

        public int getWindowMinutes() { return windowMinutes; }
        public void setWindowMinutes(int windowMinutes) { this.windowMinutes = windowMinutes; }

        public boolean isTracerouteEnabled() { return tracerouteEnabled; }
        public void setTracerouteEnabled(boolean tracerouteEnabled) { this.tracerouteEnabled = tracerouteEnabled; }

        public String getTracerouteTarget() { return tracerouteTarget; }
        public void setTracerouteTarget(String tracerouteTarget) { this.tracerouteTarget = tracerouteTarget; }
    }

    public static class Throughput {
        private boolean enabled = true;
        private long intervalMs = 1_800_000;
        private String downloadUrl = "https://speed.cloudflare.com/__down?bytes=10000000";
        private String latencyProbeHost = "1.1.1.1";
        private int latencyProbePort = 443;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public long getIntervalMs() { return intervalMs; }
        public void setIntervalMs(long intervalMs) { this.intervalMs = intervalMs; }

        public String getDownloadUrl() { return downloadUrl; }
        public void setDownloadUrl(String downloadUrl) { this.downloadUrl = downloadUrl; }

        public String getLatencyProbeHost() { return latencyProbeHost; }
        public void setLatencyProbeHost(String latencyProbeHost) { this.latencyProbeHost = latencyProbeHost; }

        public int getLatencyProbePort() { return latencyProbePort; }
        public void setLatencyProbePort(int latencyProbePort) { this.latencyProbePort = latencyProbePort; }
    }

    public static class Alerts {
        private String webhookUrl = "";
        private String telegramBotToken = "";
        private String telegramChatId = "";

        public String getWebhookUrl() { return webhookUrl; }
        public void setWebhookUrl(String webhookUrl) { this.webhookUrl = webhookUrl; }

        public String getTelegramBotToken() { return telegramBotToken; }
        public void setTelegramBotToken(String telegramBotToken) { this.telegramBotToken = telegramBotToken; }

        public String getTelegramChatId() { return telegramChatId; }
        public void setTelegramChatId(String telegramChatId) { this.telegramChatId = telegramChatId; }
    }

    public static class Interfaces {
        private String name = "auto";
        private double saturationMbps = 500.0;

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }

        public double getSaturationMbps() { return saturationMbps; }
        public void setSaturationMbps(double saturationMbps) { this.saturationMbps = saturationMbps; }
    }

    public static class Router {
        private String apiUrl = "";
        private String apiToken = "";
        private String snmpHost = "";
        private String snmpCommunity = "public";
        private String jnapUrl = "";
        private String jnapUsername = "admin";
        private String jnapPassword = "";

        public String getApiUrl() { return apiUrl; }
        public void setApiUrl(String apiUrl) { this.apiUrl = apiUrl; }

        public String getApiToken() { return apiToken; }
        public void setApiToken(String apiToken) { this.apiToken = apiToken; }

        public String getSnmpHost() { return snmpHost; }
        public void setSnmpHost(String snmpHost) { this.snmpHost = snmpHost; }

        public String getSnmpCommunity() { return snmpCommunity; }
        public void setSnmpCommunity(String snmpCommunity) { this.snmpCommunity = snmpCommunity; }

        public String getJnapUrl() { return jnapUrl; }
        public void setJnapUrl(String jnapUrl) { this.jnapUrl = jnapUrl; }

        public String getJnapUsername() { return jnapUsername; }
        public void setJnapUsername(String jnapUsername) { this.jnapUsername = jnapUsername; }

        public String getJnapPassword() { return jnapPassword; }
        public void setJnapPassword(String jnapPassword) { this.jnapPassword = jnapPassword; }
    }
}

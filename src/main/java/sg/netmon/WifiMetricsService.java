package sg.netmon;

import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class WifiMetricsService {

    public record WifiMetrics(
            boolean available,
            String ssid,
            Integer rssiDbm,
            Integer noiseDbm,
            String channel,
            Double linkRateMbps,
            String phyMode
    ) {
        public static WifiMetrics unavailable() {
            return new WifiMetrics(false, null, null, null, null, null, null);
        }
    }

    private static final Pattern MAC_SIGNAL_NOISE = Pattern.compile("Signal / Noise:\\s*(-?\\d+)\\s*dBm\\s*/\\s*(-?\\d+)\\s*dBm");
    private static final Pattern MAC_CHANNEL = Pattern.compile("Channel:\\s*([^\\r\\n]+)");
    private static final Pattern MAC_TX_RATE = Pattern.compile("Transmit Rate:\\s*([0-9]+(?:\\.[0-9]+)?)");
    private static final Pattern MAC_PHY = Pattern.compile("PHY Mode:\\s*([^\\r\\n]+)");

    private static final Pattern LINUX_SSID = Pattern.compile("(?m)^\\s*SSID:\\s*(.+)$");
    private static final Pattern LINUX_SIGNAL = Pattern.compile("signal:\\s*(-?\\d+)\\s*dBm");
    private static final Pattern LINUX_FREQ = Pattern.compile("freq:\\s*(\\d+)");
    private static final Pattern LINUX_TX_BITRATE = Pattern.compile("tx bitrate:\\s*([0-9]+(?:\\.[0-9]+)?)\\s*MBit/s");

    public WifiMetrics collect() {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("mac")) {
            String out = runCommand("system_profiler", "SPAirPortDataType");
            return parseMacAirportOutput(out);
        }
        if (os.contains("linux")) {
            String out = runCommand("iw", "dev", "wlan0", "link");
            return parseLinuxIwLinkOutput(out);
        }
        return WifiMetrics.unavailable();
    }

    private String runCommand(String... cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            if (!p.waitFor(5, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return "";
            }
            return p.exitValue() == 0 ? new String(p.getInputStream().readAllBytes()) : "";
        } catch (Exception e) {
            return "";
        }
    }

    static WifiMetrics parseMacAirportOutput(String output) {
        if (output == null || !output.contains("Current Network Information:")) {
            return WifiMetrics.unavailable();
        }
        int idx = output.indexOf("Current Network Information:");
        String section = output.substring(idx);
        // Stop before "Other Local Wi-Fi Networks:" if present
        int otherIdx = section.indexOf("Other Local Wi-Fi Networks:");
        if (otherIdx > 0) {
            section = section.substring(0, otherIdx);
        }

        Matcher sn = MAC_SIGNAL_NOISE.matcher(section);
        Integer rssi = null, noise = null;
        if (sn.find()) {
            rssi = Integer.parseInt(sn.group(1));
            noise = Integer.parseInt(sn.group(2));
        }
        Matcher ch = MAC_CHANNEL.matcher(section);
        String channel = ch.find() ? ch.group(1).trim() : null;

        Matcher tx = MAC_TX_RATE.matcher(section);
        Double rate = tx.find() ? Double.parseDouble(tx.group(1)) : null;

        Matcher phy = MAC_PHY.matcher(section);
        String phyMode = phy.find() ? phy.group(1).trim() : null;

        if (rssi == null && channel == null && rate == null) {
            return WifiMetrics.unavailable();
        }
        return new WifiMetrics(true, null, rssi, noise, channel, rate, phyMode);
    }

    static WifiMetrics parseLinuxIwLinkOutput(String output) {
        if (output == null || output.isBlank() || output.contains("Not connected.")) {
            return WifiMetrics.unavailable();
        }
        Matcher ssidM = LINUX_SSID.matcher(output);
        String ssid = ssidM.find() ? ssidM.group(1).trim() : null;

        Matcher sigM = LINUX_SIGNAL.matcher(output);
        Integer rssi = sigM.find() ? Integer.parseInt(sigM.group(1)) : null;

        Matcher freqM = LINUX_FREQ.matcher(output);
        String channel = freqM.find() ? freqM.group(1) + " MHz" : null;

        Matcher txM = LINUX_TX_BITRATE.matcher(output);
        Double rate = txM.find() ? Double.parseDouble(txM.group(1)) : null;

        if (rssi == null && rate == null) {
            return WifiMetrics.unavailable();
        }
        return new WifiMetrics(true, ssid, rssi, null, channel, rate, null);
    }
}


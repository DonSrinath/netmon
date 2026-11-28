package sg.netmon;

import org.junit.jupiter.api.Test;
import sg.netmon.TracerouteService.TraceResult;
import sg.netmon.WifiMetricsService.WifiMetrics;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DeepDiagnosticsTest {

    @Test
    void parsesTracerouteAndDetectsFailingHop() {
        String out = """
                traceroute to 1.1.1.1 (1.1.1.1), 12 hops max, 40 byte packets
                 1  192.168.0.1  0.812 ms  0.751 ms  0.690 ms
                 2  10.20.0.1  5.100 ms  4.900 ms  5.200 ms
                 3  * * *
                 4  1.1.1.1  11.400 ms  11.200 ms  11.500 ms
                """;
        TraceResult res = TracerouteService.parse("1.1.1.1", out);
        assertThat(res.hops()).hasSize(4);
        assertThat(res.hops().get(0).host()).isEqualTo("192.168.0.1");
        assertThat(res.hops().get(0).lossPct()).isEqualTo(0.0);
        assertThat(res.hops().get(2).lossPct()).isEqualTo(100.0);
        assertThat(res.failingHop()).isEqualTo(3);
    }

    @Test
    void buildsValidRfc1035DnsQueryPacket() {
        byte[] pkt = DnsResolverService.buildDnsQuery("google.com", 0x1234);
        assertThat(pkt[0]).isEqualTo((byte) 0x12);
        assertThat(pkt[1]).isEqualTo((byte) 0x34);
        assertThat(pkt[2]).isEqualTo((byte) 0x01); // RD=1
        assertThat(pkt[5]).isEqualTo((byte) 0x01); // QDCOUNT=1
        assertThat(pkt[12]).isEqualTo((byte) 6);   // "google"
        assertThat(pkt[19]).isEqualTo((byte) 3);   // "com"
        assertThat(pkt[23]).isEqualTo((byte) 0);   // root label
        assertThat(pkt[25]).isEqualTo((byte) 1);   // QTYPE=A
        assertThat(pkt[27]).isEqualTo((byte) 1);   // QCLASS=IN
    }

    @Test
    void computesMedianAndBufferbloatGrade() {
        assertThat(ThroughputService.median(List.of(10.0, 2.0, 6.0))).isEqualTo(6.0);
        assertThat(ThroughputService.median(List.of(10.0, 2.0, 6.0, 8.0))).isEqualTo(7.0);
        assertThat(ThroughputService.gradeBufferbloat(2.0)).isEqualTo("A+");
        assertThat(ThroughputService.gradeBufferbloat(15.0)).isEqualTo("A");
        assertThat(ThroughputService.gradeBufferbloat(45.0)).isEqualTo("B");
        assertThat(ThroughputService.gradeBufferbloat(120.0)).isEqualTo("C");
        assertThat(ThroughputService.gradeBufferbloat(250.0)).isEqualTo("D");
        assertThat(ThroughputService.gradeBufferbloat(null)).isEqualTo("N/A");
    }

    @Test
    void parsesMacWifiMetrics() {
        String out = """
                Wi-Fi:
                  Interfaces:
                    en0:
                      Current Network Information:
                        HomeNet:
                          PHY Mode: 802.11ax
                          Channel: 36 (5GHz, 80MHz)
                          Signal / Noise: -54 dBm / -91 dBm
                          Transmit Rate: 864
                      Other Local Wi-Fi Networks:
                        Neighbor:
                          Signal / Noise: -85 dBm / -92 dBm
                """;
        WifiMetrics w = WifiMetricsService.parseMacAirportOutput(out);
        assertThat(w.available()).isTrue();
        assertThat(w.rssiDbm()).isEqualTo(-54);
        assertThat(w.noiseDbm()).isEqualTo(-91);
        assertThat(w.channel()).isEqualTo("36 (5GHz, 80MHz)");
        assertThat(w.linkRateMbps()).isEqualTo(864.0);
        assertThat(w.phyMode()).isEqualTo("802.11ax");
    }

    @Test
    void parsesLinuxIwLinkMetrics() {
        String out = """
                Connected to aa:bb:cc:dd:ee:ff (on wlan0)
                \tSSID: OfficeWiFi
                \tfreq: 5180
                \tsignal: -61 dBm
                \ttx bitrate: 433.3 MBit/s VHT-MCS 9 80MHz
                """;
        WifiMetrics w = WifiMetricsService.parseLinuxIwLinkOutput(out);
        assertThat(w.available()).isTrue();
        assertThat(w.ssid()).isEqualTo("OfficeWiFi");
        assertThat(w.rssiDbm()).isEqualTo(-61);
        assertThat(w.channel()).isEqualTo("5180 MHz");
        assertThat(w.linkRateMbps()).isEqualTo(433.3);
    }

    @Test
    void returnsUnavailableWhenNotOnWifi() {
        assertThat(WifiMetricsService.parseMacAirportOutput("Wi-Fi:\n  Status: Off").available()).isFalse();
        assertThat(WifiMetricsService.parseLinuxIwLinkOutput("Not connected.").available()).isFalse();
    }

    @Test
    void parsesMacNetstatIbnCounters() {
        String out = """
                Name       Mtu   Network       Address            Ipkts Ierrs     Ibytes    Opkts Oerrs     Obytes  Coll
                lo0        16384 <Link#1>                         26079     0   60681876    26079     0   60681876     0
                en0        1500  <Link#7>    00:00:5e:00:53:02   913895     0 1168349562  1538018     0 1925310585     0
                en0        1500  192.168.0     192.168.0.100     913895     - 1168349562  1538018     - 1925310585     -
                """;
        var counters = InterfaceStatsService.parseMacNetstatIbn(out, "en0");
        assertThat(counters).isPresent();
        assertThat(counters.get().rxBytes()).isEqualTo(1168349562L);
        assertThat(counters.get().txBytes()).isEqualTo(1925310585L);
    }

    @Test
    void parsesLinuxProcNetDevCounters() {
        String proc = """
                Inter-|   Receive                                                |  Transmit
                 face |bytes    packets errs drop fifo frame compressed multicast|bytes    packets errs drop fifo colls carrier compressed
                    lo: 1000       10    0    0    0     0          0         0     1000      10    0    0    0     0       0          0
                  eth0: 987654321  1000  0    0    0     0          0         0 123456789   900    0    0    0     0       0          0
                """;
        var counters = InterfaceStatsService.parseLinuxProcNetDev(proc, "eth0");
        assertThat(counters).isPresent();
        assertThat(counters.get().rxBytes()).isEqualTo(987654321L);
        assertThat(counters.get().txBytes()).isEqualTo(123456789L);
    }

    @Test
    void parsesArpTableAndFiltersMulticastAndIncomplete() {
        String arp = """
                ? (192.168.0.1) at 00:00:5e:00:53:01 on en0 ifscope [ethernet]
                nas.local (192.168.0.10) at 00:00:5e:00:53:04 on en0 ifscope [ethernet]
                ? (192.168.0.55) at (incomplete) on en0 ifscope [ethernet]
                ? (224.0.0.251) at 1:0:5e:0:0:fb on en0 ifscope permanent [ethernet]
                """;
        var devices = RouterDeviceService.parseArpTable(arp);
        assertThat(devices).hasSize(2);
        assertThat(devices.get(0).ip()).isEqualTo("192.168.0.1");
        assertThat(devices.get(1).name()).isEqualTo("nas.local");
    }

    @Test
    void parsesLinksysJnapTransactionWithSignalAndNames() {
        String jnap = """
                {
                  "result": "OK",
                  "responses": [
                    {
                      "result": "OK",
                      "output": {
                        "devices": [
                          {
                            "isAuthority": true,
                            "friendlyName": "Linksys-EA8100",
                            "connections": [{"ipAddress": "192.168.0.1", "macAddress": "00:00:5E:00:53:01"}]
                          },
                          {
                            "isAuthority": false,
                            "friendlyName": "MacBook-Pro",
                            "connections": [{"ipAddress": "192.168.0.100", "macAddress": "00:00:5E:00:53:02"}]
                          },
                          {
                            "isAuthority": false,
                            "friendlyName": "iPhone",
                            "connections": [{"ipAddress": "192.168.0.101", "macAddress": "00:00:5E:00:53:03"}]
                          },
                          {
                            "isAuthority": false,
                            "friendlyName": "Offline-TV",
                            "connections": []
                          }
                        ]
                      }
                    },
                    {
                      "result": "OK",
                      "output": {
                        "connections": [
                          {"macAddress": "00:00:5E:00:53:02"},
                          {"macAddress": "00:00:5E:00:53:03", "wireless": {"band": "5GHz", "signalDecibels": -52}}
                        ]
                      }
                    }
                  ]
                }
                """;
        var devices = RouterDeviceService.parseJnapTransaction(jnap, new com.fasterxml.jackson.databind.ObjectMapper());
        assertThat(devices).hasSize(2);
        assertThat(devices.get(0).name()).isEqualTo("MacBook-Pro");
        assertThat(devices.get(0).connectionType()).isEqualTo("Ethernet");
        assertThat(devices.get(1).name()).isEqualTo("iPhone");
        assertThat(devices.get(1).connectionType()).isEqualTo("Wi-Fi 5GHz");
        assertThat(devices.get(1).signalDbm()).isEqualTo(-52);
    }

    @Test
    void rejectsInvalidTracerouteTargetsAndDnsDomains() {
        assertThat(TracerouteService.isValidTarget("1.1.1.1")).isTrue();
        assertThat(TracerouteService.isValidTarget("google.com")).isTrue();
        assertThat(TracerouteService.isValidTarget("-f")).isFalse();
        assertThat(TracerouteService.isValidTarget("1.1.1.1; rm -rf /")).isFalse();
        assertThat(TracerouteService.isValidTarget("")).isFalse();

        assertThat(DnsResolverService.isValidDomain("google.com")).isTrue();
        assertThat(DnsResolverService.isValidDomain("sub-1.example.org")).isTrue();
        assertThat(DnsResolverService.isValidDomain("-bad.com")).isFalse();
        assertThat(DnsResolverService.isValidDomain("bad..domain")).isFalse();
        assertThat(DnsResolverService.isValidDomain("bad domain.com")).isFalse();
    }
}


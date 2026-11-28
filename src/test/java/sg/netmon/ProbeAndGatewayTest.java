package sg.netmon;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ProbeAndGatewayTest {

    @Test
    void parsesMacOsPingOutput() {
        String macOut = """
                PING 192.168.0.1 (192.168.0.1): 56 data bytes
                64 bytes from 192.168.0.1: icmp_seq=0 ttl=64 time=0.636 ms

                --- 192.168.0.1 ping statistics ---
                1 packets transmitted, 1 packets received, 0.0% packet loss
                """;
        assertThat(ProbeService.parsePingMs(macOut)).isEqualTo(0.636);
    }

    @Test
    void parsesLinuxPingOutput() {
        String linuxOut = """
                PING 192.168.1.1 (192.168.1.1) 56(84) bytes of data.
                64 bytes from 192.168.1.1: icmp_seq=1 ttl=64 time=12.4 ms

                --- 192.168.1.1 ping statistics ---
                1 packets transmitted, 1 received, 0% packet loss, time 0ms
                """;
        assertThat(ProbeService.parsePingMs(linuxOut)).isEqualTo(12.4);
    }

    @Test
    void parsesSubMillisecondPingOutput() {
        assertThat(ProbeService.parsePingMs("64 bytes from 127.0.0.1: icmp_seq=1 ttl=64 time<1 ms"))
                .isEqualTo(1.0);
    }

    @Test
    void returnsNullOnFailedPingOutput() {
        String failOut = """
                PING 192.168.99.1 (192.168.99.1): 56 data bytes
                --- 192.168.99.1 ping statistics ---
                1 packets transmitted, 0 packets received, 100.0% packet loss
                """;
        assertThat(ProbeService.parsePingMs(failOut)).isNull();
    }

    @Test
    void parsesMacRouteDefaultOutput() {
        String out = """
                   route to: default
                destination: default
                       mask: default
                    gateway: 192.168.0.1
                  interface: en0
                """;
        assertThat(GatewayDetector.parseMacRouteOutput(out)).contains("192.168.0.1");
    }

    @Test
    void parsesLinuxIpRouteDefaultOutput() {
        String out = "default via 10.0.0.1 dev eth0 proto dhcp src 10.0.0.42 metric 100\n";
        assertThat(GatewayDetector.parseLinuxRouteOutput(out)).contains("10.0.0.1");
    }

    @Test
    void resolveGatewayUsesExplicitConfig() {
        GatewayDetector detector = new GatewayDetector();
        assertThat(detector.resolveGateway("10.1.2.3", "192.168.1.1")).isEqualTo("10.1.2.3");
    }
}


package sg.netmon;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import sg.netmon.DiagnosisService.Diagnosis;
import sg.netmon.DiagnosisService.Stat;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DiagnosisServiceTest {

    private NetmonProperties props;
    private DiagnosisService service;

    @BeforeEach
    void setUp() {
        props = new NetmonProperties();
        service = new DiagnosisService(null, props);
    }

    @Test
    void noDataWhenStatsEmpty() {
        Diagnosis d = service.evaluate(15, List.of());
        assertThat(d.verdict()).isEqualTo("NO_DATA");
        assertThat(d.findings()).isEmpty();
    }

    @Test
    void healthyWhenAllLayersWithinThresholds() {
        Diagnosis d = service.evaluate(15, List.of(
                new Stat("gateway", 1.0, 2.5, 0.3, 0.0, 20),
                new Stat("tcp", 8.0, 15.0, 1.2, 0.0, 40),
                new Stat("dns", 12.0, 25.0, 3.0, 0.0, 60),
                new Stat("http", 40.0, 180.0, 10.0, 0.0, 40)
        ));
        assertThat(d.verdict()).isEqualTo("HEALTHY");
        assertThat(d.findings()).isEmpty();
    }

    @Test
    void localNetworkTakesPrecedenceOverDownstreamIssues() {
        Diagnosis d = service.evaluate(15, List.of(
                new Stat("gateway", 15.0, 45.0, 8.0, 0.0, 20),
                new Stat("tcp", 100.0, 200.0, 20.0, 10.0, 40),
                new Stat("dns", 200.0, 300.0, 15.0, 10.0, 60),
                new Stat("http", 500.0, 1500.0, 50.0, 10.0, 40)
        ));
        assertThat(d.verdict()).isEqualTo("LOCAL_NETWORK");
        assertThat(d.findings()).hasSize(1);
    }

    @Test
    void localNetworkTriggeredByGatewayLossEvenIfP95Null() {
        Diagnosis d = service.evaluate(15, List.of(
                new Stat("gateway", null, null, null, 100.0, 10),
                new Stat("tcp", 8.0, 12.0, 1.0, 0.0, 20)
        ));
        assertThat(d.verdict()).isEqualTo("LOCAL_NETWORK");
    }

    @Test
    void ispOrUpstreamWhenTcpExceedsThreshold() {
        Diagnosis d = service.evaluate(15, List.of(
                new Stat("gateway", 1.0, 3.0, 0.2, 0.0, 20),
                new Stat("tcp", 90.0, 150.0, 15.0, 0.0, 40),
                new Stat("dns", 10.0, 20.0, 2.0, 0.0, 60),
                new Stat("http", 50.0, 120.0, 5.0, 0.0, 40)
        ));
        assertThat(d.verdict()).isEqualTo("ISP_OR_UPSTREAM");
        assertThat(d.findings()).hasSize(1);
    }

    @Test
    void dnsWhenDnsExceedsThreshold() {
        Diagnosis d = service.evaluate(15, List.of(
                new Stat("gateway", 1.0, 3.0, 0.2, 0.0, 20),
                new Stat("tcp", 8.0, 15.0, 1.0, 0.0, 40),
                new Stat("dns", 80.0, 220.0, 25.0, 0.0, 60),
                new Stat("http", 50.0, 120.0, 5.0, 0.0, 40)
        ));
        assertThat(d.verdict()).isEqualTo("DNS");
        assertThat(d.findings()).hasSize(1);
    }

    @Test
    void bandwidthOrRemoteWhenHttpExceedsThreshold() {
        Diagnosis d = service.evaluate(15, List.of(
                new Stat("gateway", 1.0, 3.0, 0.2, 0.0, 20),
                new Stat("tcp", 8.0, 15.0, 1.0, 0.0, 40),
                new Stat("dns", 10.0, 20.0, 2.0, 0.0, 60),
                new Stat("http", 600.0, 1800.0, 120.0, 0.0, 40)
        ));
        assertThat(d.verdict()).isEqualTo("BANDWIDTH_OR_REMOTE");
        assertThat(d.findings()).hasSize(1);
    }

    @Test
    void customConfiguredThresholdsAreRespected() {
        props.getThresholds().getGateway().setP95Ms(5.0);
        Diagnosis d = service.evaluate(15, List.of(
                new Stat("gateway", 3.0, 6.0, 0.5, 0.0, 20)
        ));
        assertThat(d.verdict()).isEqualTo("LOCAL_NETWORK");
    }
}


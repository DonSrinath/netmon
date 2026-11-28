package sg.netmon;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import sg.netmon.DiagnosisService.Stat;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EventDetectorServiceTest {

    private FakeEventRepository repo;
    private EventDetectorService detector;

    @BeforeEach
    void setUp() {
        repo = new FakeEventRepository();
        NetmonProperties props = new NetmonProperties();
        props.getEvents().setOpenConsecutive(3);
        props.getEvents().setCloseConsecutive(2);
        props.getEvents().setTracerouteEnabled(false);
        detector = new EventDetectorService(repo, props, new ObjectMapper(), null, null, null, null, null, null);
    }

    @Test
    void opensUpdatesAndClosesEventAfterConsecutiveCycles() {
        List<Stat> badTcp1 = List.of(new Stat("tcp", 100.0, 150.0, 10.0, 0.0, 10));
        List<Stat> badTcp2 = List.of(new Stat("tcp", 110.0, 210.0, 12.0, 8.0, 10));
        List<Stat> healthyTcp = List.of(new Stat("tcp", 8.0, 14.0, 1.0, 0.0, 10));

        // 2 breaches -> not open yet
        detector.evaluateCycle(badTcp1);
        detector.evaluateCycle(badTcp1);
        assertThat(repo.events).isEmpty();

        // 3rd consecutive breach -> opens event #1
        detector.evaluateCycle(badTcp1);
        assertThat(repo.events).hasSize(1);
        FakeEvent ev = repo.events.getFirst();
        assertThat(ev.layer).isEqualTo("tcp");
        assertThat(ev.peakP95).isEqualTo(150.0);
        assertThat(ev.peakLoss).isEqualTo(0.0);
        assertThat(ev.closed).isFalse();
        assertThat(ev.snapshot).contains("\"layer\":\"tcp\"");

        // 4th breach -> updates peaks
        detector.evaluateCycle(badTcp2);
        assertThat(ev.peakP95).isEqualTo(210.0);
        assertThat(ev.peakLoss).isEqualTo(8.0);
        assertThat(ev.closed).isFalse();

        // 1 healthy cycle -> still open
        detector.evaluateCycle(healthyTcp);
        assertThat(ev.closed).isFalse();

        // 2nd consecutive healthy cycle -> closes event
        detector.evaluateCycle(healthyTcp);
        assertThat(ev.closed).isTrue();
    }

    @Test
    void healthyBlipResetsBreachCounterBeforeOpening() {
        List<Stat> badGw = List.of(new Stat("gateway", 25.0, 50.0, 5.0, 0.0, 10));
        List<Stat> okGw = List.of(new Stat("gateway", 1.0, 2.0, 0.2, 0.0, 10));

        detector.evaluateCycle(badGw);
        detector.evaluateCycle(badGw);
        detector.evaluateCycle(okGw); // resets counter
        detector.evaluateCycle(badGw);
        detector.evaluateCycle(badGw);

        assertThat(repo.events).isEmpty();
    }

    static class FakeEvent {
        long id;
        String layer;
        Double peakP95;
        double peakLoss;
        String snapshot;
        boolean closed;
    }

    static class FakeEventRepository extends EventRepository {
        final List<FakeEvent> events = new ArrayList<>();

        FakeEventRepository() {
            super(null);
        }

        @Override
        public long openEvent(String layer, Double peakP95, double peakLoss, String snapshot) {
            FakeEvent e = new FakeEvent();
            e.id = events.size() + 1;
            e.layer = layer;
            e.peakP95 = peakP95;
            e.peakLoss = peakLoss;
            e.snapshot = snapshot;
            events.add(e);
            return e.id;
        }

        @Override
        public void updatePeaks(long id, Double peakP95, double peakLoss) {
            FakeEvent e = events.get((int) id - 1);
            if (peakP95 != null && (e.peakP95 == null || peakP95 > e.peakP95)) {
                e.peakP95 = peakP95;
            }
            if (peakLoss > e.peakLoss) {
                e.peakLoss = peakLoss;
            }
        }

        @Override
        public void closeEvent(long id) {
            events.get((int) id - 1).closed = true;
        }
    }
}

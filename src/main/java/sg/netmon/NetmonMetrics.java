package sg.netmon;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@Component
public class NetmonMetrics {

    private final MeterRegistry registry;
    private final Map<String, AtomicReference<Double>> latencyByKey = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> okByKey = new ConcurrentHashMap<>();
    private final AtomicInteger openEvents = new AtomicInteger(0);

    public NetmonMetrics(MeterRegistry registry) {
        this.registry = registry;
        Gauge.builder("netmon_open_events", openEvents, AtomicInteger::get)
                .description("Currently open slowdown events")
                .register(registry);
    }

    public void recordSample(ProbeService.Sample sample) {
        String key = sample.kind() + "|" + sample.target();
        AtomicReference<Double> latRef = latencyByKey.computeIfAbsent(key, k -> {
            AtomicReference<Double> ref = new AtomicReference<>(Double.NaN);
            Gauge.builder("netmon_probe_latency_ms", ref, r -> {
                        Double v = r.get();
                        return v != null ? v : Double.NaN;
                    })
                    .description("Latest probe latency in milliseconds")
                    .tag("kind", sample.kind())
                    .tag("target", sample.target())
                    .register(registry);
            return ref;
        });
        latRef.set(sample.ms() != null ? sample.ms() : Double.NaN);

        AtomicInteger okRef = okByKey.computeIfAbsent(key, k -> {
            AtomicInteger ref = new AtomicInteger(0);
            Gauge.builder("netmon_probe_ok", ref, AtomicInteger::get)
                    .description("Latest probe success status (1=ok, 0=fail)")
                    .tag("kind", sample.kind())
                    .tag("target", sample.target())
                    .register(registry);
            return ref;
        });
        okRef.set(sample.ok() ? 1 : 0);
    }

    public void setOpenEventsCount(int count) {
        openEvents.set(count);
    }
}


package sg.netmon;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

@Service
public class EventDetectorService {

    private static final Logger log = LoggerFactory.getLogger(EventDetectorService.class);
    private static final List<String> LAYERS = List.of("gateway", "tcp", "dns", "http");

    private final EventRepository repo;
    private final NetmonProperties props;
    private final ObjectMapper mapper;
    private final TracerouteService tracerouteService;
    private final WifiMetricsService wifiMetricsService;
    private final InterfaceStatsService interfaceStatsService;
    private final RouterDeviceService routerDeviceService;
    private final AlertService alertService;
    private final NetmonMetrics metrics;
    private final Executor snapshotExecutor = Executors.newVirtualThreadPerTaskExecutor();

    private final Map<String, Integer> breachCounts = new ConcurrentHashMap<>();
    private final Map<String, Integer> healthyCounts = new ConcurrentHashMap<>();
    private final Map<String, Long> openEventIds = new ConcurrentHashMap<>();

    public EventDetectorService(EventRepository repo,
                                NetmonProperties props,
                                ObjectMapper mapper,
                                TracerouteService tracerouteService,
                                WifiMetricsService wifiMetricsService,
                                InterfaceStatsService interfaceStatsService,
                                RouterDeviceService routerDeviceService,
                                AlertService alertService,
                                NetmonMetrics metrics) {
        this.repo = repo;
        this.props = props;
        this.mapper = mapper;
        this.tracerouteService = tracerouteService;
        this.wifiMetricsService = wifiMetricsService;
        this.interfaceStatsService = interfaceStatsService;
        this.routerDeviceService = routerDeviceService;
        this.alertService = alertService;
        this.metrics = metrics;
    }

    @PostConstruct
    void loadOpenEvents() {
        try {
            for (var row : repo.findOpenEvents()) {
                openEventIds.putIfAbsent(row.layer(), row.id());
            }
            if (metrics != null) {
                metrics.setOpenEventsCount(openEventIds.size());
            }
            if (!openEventIds.isEmpty()) {
                log.info("Resumed tracking {} open slowdown event(s): {}", openEventIds.size(), openEventIds);
            }
        } catch (Exception e) {
            log.warn("Could not load open events on startup: {}", e.getMessage());
        }
    }

    /** Evaluates the latest stats per layer and opens/updates/closes slowdown events. */
    public synchronized void evaluateCycle(List<DiagnosisService.Stat> stats) {
        if (stats == null || stats.isEmpty()) return;

        Map<String, DiagnosisService.Stat> byLayer = new HashMap<>();
        stats.forEach(s -> byLayer.put(s.kind(), s));

        int openThreshold = Math.max(1, props.getEvents().getOpenConsecutive());
        int closeThreshold = Math.max(1, props.getEvents().getCloseConsecutive());

        for (String layer : LAYERS) {
            DiagnosisService.Stat stat = byLayer.get(layer);
            if (stat == null) continue;

            boolean bad = DiagnosisService.isBad(stat, thresholdFor(layer));
            Long openId = openEventIds.get(layer);

            if (bad) {
                healthyCounts.put(layer, 0);
                int breaches = breachCounts.merge(layer, 1, Integer::sum);

                if (openId == null && breaches >= openThreshold) {
                    String initialSnapshot = buildSnapshotJson(layer, stats, null, null, null, null);
                    long id = repo.openEvent(layer, stat.p95(), stat.lossPct(), initialSnapshot);
                    openEventIds.put(layer, id);
                    if (metrics != null) metrics.setOpenEventsCount(openEventIds.size());
                    log.warn("Opened slowdown event #{} on layer={} (p95={}, loss={}%)",
                            id, layer, stat.p95(), stat.lossPct());

                    if (alertService != null) {
                        alertService.notifyOpen(id, layer, stat.p95(), stat.lossPct());
                    }
                    enrichSnapshotAsync(id, layer, stats);
                } else if (openId != null) {
                    repo.updatePeaks(openId, stat.p95(), stat.lossPct());
                }
            } else {
                breachCounts.put(layer, 0);
                if (openId != null) {
                    int healthy = healthyCounts.merge(layer, 1, Integer::sum);
                    if (healthy >= closeThreshold) {
                        repo.closeEvent(openId);
                        openEventIds.remove(layer);
                        healthyCounts.put(layer, 0);
                        if (metrics != null) metrics.setOpenEventsCount(openEventIds.size());
                        log.info("Closed slowdown event #{} on layer={}", openId, layer);
                        if (alertService != null) {
                            alertService.notifyClose(openId, layer);
                        }
                    }
                }
            }
        }
    }

    private NetmonProperties.LayerThreshold thresholdFor(String layer) {
        NetmonProperties.Thresholds t = props.getThresholds();
        return switch (layer) {
            case "gateway" -> t.getGateway();
            case "tcp" -> t.getTcp();
            case "dns" -> t.getDns();
            case "http" -> t.getHttp();
            default -> null;
        };
    }

    private void enrichSnapshotAsync(long eventId, String layer, List<DiagnosisService.Stat> stats) {
        boolean doTrace = props.getEvents().isTracerouteEnabled() && tracerouteService != null && !"gateway".equals(layer);
        boolean doWifi = wifiMetricsService != null;
        boolean doIface = interfaceStatsService != null;
        boolean doTopTalker = routerDeviceService != null && ("http".equals(layer) || "gateway".equals(layer));
        if (!doTrace && !doWifi && !doIface && !doTopTalker) return;

        snapshotExecutor.execute(() -> {
            TracerouteService.TraceResult trace = doTrace
                    ? tracerouteService.trace(props.getEvents().getTracerouteTarget())
                    : null;
            WifiMetricsService.WifiMetrics wifi = doWifi ? wifiMetricsService.collect() : null;
            InterfaceStatsService.InterfaceRate ifaceRate = doIface ? interfaceStatsService.getLatestRate() : null;
            RouterDeviceService.DeviceTraffic topTalker = doTopTalker
                    ? routerDeviceService.getTopTalker().orElse(null)
                    : null;
            if (trace != null || (wifi != null && wifi.available()) || ifaceRate != null || topTalker != null) {
                String enriched = buildSnapshotJson(layer, stats, trace, wifi, ifaceRate, topTalker);
                repo.updateSnapshot(eventId, enriched);
            }
        });
    }

    private String buildSnapshotJson(String layer,
                                     List<DiagnosisService.Stat> stats,
                                     TracerouteService.TraceResult trace,
                                     WifiMetricsService.WifiMetrics wifi,
                                     InterfaceStatsService.InterfaceRate ifaceRate,
                                     RouterDeviceService.DeviceTraffic topTalker) {
        try {
            Map<String, Object> snap = new LinkedHashMap<>();
            snap.put("capturedAt", Instant.now().toString());
            snap.put("layer", layer);
            snap.put("stats", stats);
            if (trace != null) snap.put("traceroute", trace);
            if (wifi != null && wifi.available()) snap.put("wifi", wifi);
            if (ifaceRate != null) snap.put("interfaceRate", ifaceRate);
            if (topTalker != null) snap.put("topTalker", topTalker);
            return mapper.writeValueAsString(snap);
        } catch (Exception e) {
            return null;
        }
    }
}

package sg.netmon;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

@Service
public class AlertService {

    private static final Logger log = LoggerFactory.getLogger(AlertService.class);

    private final NetmonProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final Executor executor = Executors.newVirtualThreadPerTaskExecutor();

    public AlertService(NetmonProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
    }

    public void notifyOpen(long eventId, String layer, Double p95, double lossPct) {
        String text = String.format("[netmon] ALERT: Slowdown #%d opened on %s (p95=%s ms, loss=%.1f%%)",
                eventId, layer, p95 != null ? String.format("%.1f", p95) : "n/a", lossPct);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", "OPEN");
        payload.put("id", eventId);
        payload.put("layer", layer);
        payload.put("p95Ms", p95);
        payload.put("lossPct", lossPct);
        payload.put("timestamp", Instant.now().toString());
        payload.put("message", text);
        dispatchAsync(text, payload);
    }

    public void notifyClose(long eventId, String layer) {
        String text = String.format("[netmon] RESOLVED: Slowdown #%d on %s has recovered", eventId, layer);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", "CLOSE");
        payload.put("id", eventId);
        payload.put("layer", layer);
        payload.put("timestamp", Instant.now().toString());
        payload.put("message", text);
        dispatchAsync(text, payload);
    }

    /** Synchronously sends a test alert to all configured channels and returns delivery status. */
    public Map<String, Object> sendTestAlert() {
        NetmonProperties.Alerts cfg = props.getAlerts();
        Map<String, Object> result = new LinkedHashMap<>();
        String text = "[netmon] TEST: Alerting is connected and working (" + Instant.now() + ")";
        Map<String, Object> payload = Map.of(
                "event", "TEST",
                "timestamp", Instant.now().toString(),
                "message", text
        );

        if (cfg != null && cfg.getWebhookUrl() != null && !cfg.getWebhookUrl().isBlank()) {
            result.put("webhook", postJsonStatus(cfg.getWebhookUrl().trim(), payload));
        } else {
            result.put("webhook", "not_configured");
        }

        if (cfg != null && cfg.getTelegramBotToken() != null && !cfg.getTelegramBotToken().isBlank()
                && cfg.getTelegramChatId() != null && !cfg.getTelegramChatId().isBlank()) {
            String url = "https://api.telegram.org/bot" + cfg.getTelegramBotToken().trim() + "/sendMessage";
            Map<String, Object> body = Map.of("chat_id", cfg.getTelegramChatId().trim(), "text", text);
            result.put("telegram", postJsonStatus(url, body));
        } else {
            result.put("telegram", "not_configured");
        }
        return result;
    }

    private void dispatchAsync(String text, Map<String, Object> payload) {
        NetmonProperties.Alerts cfg = props.getAlerts();
        if (cfg == null) return;

        if (cfg.getWebhookUrl() != null && !cfg.getWebhookUrl().isBlank()) {
            executor.execute(() -> postJson(cfg.getWebhookUrl().trim(), payload));
        }
        if (cfg.getTelegramBotToken() != null && !cfg.getTelegramBotToken().isBlank()
                && cfg.getTelegramChatId() != null && !cfg.getTelegramChatId().isBlank()) {
            String url = "https://api.telegram.org/bot" + cfg.getTelegramBotToken().trim() + "/sendMessage";
            Map<String, Object> body = Map.of("chat_id", cfg.getTelegramChatId().trim(), "text", text);
            executor.execute(() -> postJson(url, body));
        }
    }

    private void postJson(String url, Object body) {
        String status = postJsonStatus(url, body);
        if (!"ok".equals(status)) {
            log.warn("Alert delivery failed: {}", status);
        }
    }

    private String postJsonStatus(String url, Object body) {
        try {
            String json = mapper.writeValueAsString(body);
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() >= 400) {
                return "HTTP " + res.statusCode() + ": " + res.body();
            }
            return "ok";
        } catch (Exception e) {
            return "error: " + e.getMessage();
        }
    }
}


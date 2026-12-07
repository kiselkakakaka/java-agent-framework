package dev.kiselka.agent.desktop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * HTTP-клиент чата: разговор с REST API бэкенда агента.
 * Бэкенд локальный (тот же ПК) или удалённый — разница только в base-url.
 */
public class ChatApi {

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final ObjectMapper mapper = new ObjectMapper();
    private final String baseUrl;

    public ChatApi(String baseUrl) {
        String trimmed = baseUrl.trim();
        this.baseUrl = trimmed.endsWith("/")
                ? trimmed.substring(0, trimmed.length() - 1)
                : trimmed;
    }

    /** Жив ли бэкенд: GET /api/health. */
    public boolean ping() {
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder()
                            .uri(URI.create(baseUrl + "/health"))
                            .timeout(Duration.ofSeconds(5))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200;
        } catch (Exception e) {
            return false;
        }
    }

    /** Отправка сообщения: POST /api/chat, ответ агента + саджесты из меты. */
    public Reply send(String sessionId, String message) throws Exception {
        String payload = mapper.writeValueAsString(mapper.createObjectNode()
                .put("sessionId", sessionId)
                .put("message", message));

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/chat"))
                // локальная модель на слабом ПК отвечает неспешно — даём 6 минут
                .timeout(Duration.ofMinutes(6))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("Бэкенд вернул HTTP " + response.statusCode());
        }

        JsonNode root = mapper.readTree(response.body());
        JsonNode meta = root.path("meta");
        List<String> suggestions = new ArrayList<>();
        JsonNode chips = meta.path("suggestions");
        if (chips.isArray()) {
            chips.forEach(chip -> suggestions.add(chip.asText()));
        }
        return new Reply(
                root.path("answer").asText(""),
                suggestions,
                meta.path("skill").asText("assistant"),
                meta.path("durationMs").asLong(0));
    }

    /** Список навыков агента: GET /api/skills — для кнопки «Навыки» и окна «что ты умеешь». */
    public List<SkillInfo> skills() throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/skills"))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("Бэкенд вернул HTTP " + response.statusCode());
        }
        List<SkillInfo> result = new ArrayList<>();
        for (JsonNode node : mapper.readTree(response.body())) {
            List<String> params = new ArrayList<>();
            JsonNode parameters = node.path("parameters");
            if (parameters.isArray()) {
                for (JsonNode p : parameters) {
                    String mark = p.path("required").asBoolean(false) ? "" : " (необязательный)";
                    params.add(p.path("name").asText("") + mark);
                }
            }
            result.add(new SkillInfo(
                    node.path("name").asText(""),
                    node.path("description").asText(""),
                    node.path("type").asText("code"),
                    params));
        }
        return result;
    }

    /** Описание одного навыка из реестра бэкенда. */
    public record SkillInfo(String name, String description, String type, List<String> parameters) {
    }

    public record Reply(String answer, List<String> suggestions, String skill, long durationMs) {
    }
}

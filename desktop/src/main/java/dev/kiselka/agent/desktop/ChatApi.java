package dev.kiselka.agent.desktop;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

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

    private final String profileKey;

    public ChatApi(String baseUrl, String profileKey) {
        this.profileKey = profileKey;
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
                .header("X-Workspace-Key", profileKey)
                // генерация изображений в первый запуск качает ~7 ГБ весов:
                // даём полчаса, чтобы не оборвать длинную операцию
                .timeout(Duration.ofMinutes(30))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException(describeBackendError(response));
        }

        JsonNode root = mapper.readTree(response.body());
        JsonNode meta = root.path("meta");
        List<String> suggestions = new ArrayList<>();
        JsonNode chips = meta.path("suggestions");
        if (chips.isArray()) {
            chips.forEach(chip -> suggestions.add(chip.asText()));
        }
        List<Map<String, Object>> attachments = new ArrayList<>();
        JsonNode files = meta.path("attachments");
        if (files.isArray()) {
            files.forEach(file -> attachments.add(
                    mapper.convertValue(file, new TypeReference<Map<String, Object>>() {
                    })));
        }
        return new Reply(
                root.path("answer").asText(""),
                suggestions,
                meta.path("skill").asText("assistant"),
                meta.path("durationMs").asLong(0),
                attachments);
    }

    /**
     * Живой прогресс генерации изображений: SSE-поток GET /api/imagegen/stream.
     * Блокирующий метод — вызывай из отдельного потока; каждое событие
     * (этап, шаги, ETA, превью-картинка) отдаётся в onEvent.
     */
    public void streamProgress(String sessionId, Consumer<Map<String, Object>> onEvent) throws Exception {
        String streamId = request("/workspace?sessionId=" + sessionId, "GET").path("streamId").asText();
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/imagegen/stream?sessionId=" + streamId))
                .header("Accept", "text/event-stream")
                .GET()
                .build();
        HttpResponse<java.util.stream.Stream<String>> response =
                http.send(request, HttpResponse.BodyHandlers.ofLines());
        if (response.statusCode() != 200) {
            StringBuilder body = new StringBuilder();
            try (java.util.stream.Stream<String> lines = response.body()) {
                lines.forEach(line -> body.append(line).append('\n'));
            }
            throw new IllegalStateException(describeBackendError(response.statusCode(), body.toString()));
        }
        try (java.util.stream.Stream<String> lines = response.body()) {
            for (String line : (Iterable<String>) lines::iterator) {
                if (line.startsWith("data:") && line.length() > 5) {
                    String json = line.substring(5).strip();
                    if (!json.isEmpty()) {
                        onEvent.accept(mapper.readValue(json, new TypeReference<Map<String, Object>>() {
                        }));
                    }
                }
            }
        }
    }

    private JsonNode request(String path, String method) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("X-Workspace-Key", profileKey).timeout(Duration.ofSeconds(15))
                .method(method, HttpRequest.BodyPublishers.noBody()).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new IllegalStateException(describeBackendError(response));
        return mapper.readTree(response.body());
    }

    public JsonNode runs() throws Exception {
        return request("/workspace/runs", "GET");
    }

    public void seen(long id) throws Exception {
        request("/workspace/runs/" + id + "/seen", "POST");
    }

    public String upload(Path path) throws Exception {
        if (!Files.isRegularFile(path) || Files.size(path) > 10 * 1024 * 1024) {
            throw new IllegalArgumentException("Выберите файл до 10 МБ");
        }
        String boundary = "Kiselka" + UUID.randomUUID();
        String name = path.getFileName().toString().replaceAll("[\\p{Cntrl}\"\\\\]", "_");
        String prefix = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                + name + "\"\r\nContent-Type: application/octet-stream\r\n\r\n";
        var body = HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofString(prefix),
                HttpRequest.BodyPublishers.ofFile(path), HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
        var request = HttpRequest.newBuilder(URI.create(baseUrl + "/workspace/files"))
                .header("X-Workspace-Key", profileKey).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .timeout(Duration.ofMinutes(2)).POST(body).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new IllegalStateException(describeBackendError(response));
        String id = mapper.readTree(response.body()).path("id").asText();
        return "Добавлен документ №" + id + " · " + name + "\nНапишите «Перескажи документ " + id
                + "» или «По документу " + id + ": какие сроки?»";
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
            throw new IllegalStateException(describeBackendError(response));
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

    private String describeBackendError(HttpResponse<String> response) {
        return describeBackendError(response.statusCode(), response.body());
    }

    /** Текст ошибки бэкенда для пользователя: тело содержит JSON {"error": "..."} с причиной. */
    private String describeBackendError(int statusCode, String body) {
        String reason = "";
        try {
            JsonNode error = mapper.readTree(body).path("error");
            String text = error.asText("");
            if (!text.isBlank()) {
                reason = ": " + text;
            }
        } catch (Exception ignored) {
            // тело не JSON — покажем просто код
        }
        return "Бэкенд вернул HTTP " + statusCode + reason;
    }

    public record Reply(String answer, List<String> suggestions, String skill, long durationMs,
                        List<Map<String, Object>> attachments) {
    }
}

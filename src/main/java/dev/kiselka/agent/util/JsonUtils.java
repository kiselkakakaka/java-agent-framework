package dev.kiselka.agent.util;

/**
 * Достаёт JSON из сырого ответа LLM: срезает markdown-блоки ```json
 * и любой текст до первой / после последней фигурной скобки.
 */
public final class JsonUtils {

    private JsonUtils() {
    }

    public static String extractJson(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("Ответ LLM пустой");
        }
        String cleaned = raw.trim();
        if (cleaned.contains("```")) {
            cleaned = cleaned.replaceAll("```(json)?", "").trim();
        }
        int start = cleaned.indexOf('{');
        int end = cleaned.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new IllegalArgumentException("В ответе LLM нет JSON-объекта: " + preview(raw));
        }
        return cleaned.substring(start, end + 1);
    }

    private static String preview(String raw) {
        return raw.length() > 120 ? raw.substring(0, 120) + "…" : raw;
    }
}

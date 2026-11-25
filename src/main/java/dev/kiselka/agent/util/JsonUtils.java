package dev.kiselka.agent.util;

/**
 * Достаёт JSON из сырого ответа LLM: срезает markdown-блоки ```json
 * и любой текст вокруг. Понимает и объекты {...}, и массивы [...].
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
        int start = minIndex(cleaned.indexOf('{'), cleaned.indexOf('['));
        int end = maxIndex(cleaned.lastIndexOf('}'), cleaned.lastIndexOf(']'));
        if (start < 0 || end <= start) {
            throw new IllegalArgumentException("В ответе LLM нет JSON: " + preview(raw));
        }
        return cleaned.substring(start, end + 1);
    }

    private static int minIndex(int a, int b) {
        if (a < 0) return b;
        if (b < 0) return a;
        return Math.min(a, b);
    }

    private static int maxIndex(int a, int b) {
        return Math.max(a, b);
    }

    private static String preview(String raw) {
        return raw.length() > 120 ? raw.substring(0, 120) + "…" : raw;
    }
}

package dev.kiselka.agent.agent;

import java.util.List;
import java.util.Map;

/**
 * Ответ агента: текст для пользователя плюс мета — каким навыком обработан запрос,
 * идёт ли цикл уточнения, какие подсказки показать, какие файлы приложены
 * (например, сгенерированная картинка и путь к исходнику). Мета отображается
 * в веб-чате и упрощает отладку конвейера.
 */
public record AgentAnswer(String answer, Meta meta) {

    public record Meta(
            String skill,
            String skillType,
            Double confidence,
            Map<String, Object> arguments,
            boolean clarified,
            List<String> missing,
            boolean cancelled,
            List<String> suggestions,
            long durationMs,
            List<Map<String, Object>> attachments
    ) {

        static Meta assistant(Double confidence, List<String> suggestions, long durationMs) {
            return new Meta("assistant", "assistant", confidence, Map.of(),
                    false, List.of(), false, suggestions, durationMs, List.of());
        }

        static Meta skill(String skill, String skillType, Double confidence,
                          Map<String, Object> arguments, List<String> suggestions, long durationMs) {
            return new Meta(skill, skillType, confidence, arguments,
                    false, List.of(), false, suggestions, durationMs, attachmentsOf(arguments));
        }

        static Meta clarification(String skill, Double confidence, List<String> missing,
                                  List<String> suggestions, long durationMs) {
            return new Meta(skill, null, confidence, Map.of(),
                    true, missing, false, suggestions, durationMs, List.of());
        }

        static Meta cancelled(String skill, List<String> suggestions, long durationMs) {
            return new Meta(skill, null, null, Map.of(),
                    false, List.of(), true, suggestions, durationMs, List.of());
        }

        /** Запрос остановлен guard'ом: причина блокировки лежит в arguments.reason. */
        static Meta blocked(String reason, long durationMs) {
            return new Meta("guard", "guard", 1.0, Map.of("reason", reason),
                    false, List.of(), false, List.of(), durationMs, List.of());
        }

        static Meta error(long durationMs) {
            return new Meta("error", "error", null, Map.of(),
                    false, List.of(), false, List.of(), durationMs, List.of());
        }

        /** Навык может объявить вложения ключом "attachments" в своей мете. */
        @SuppressWarnings("unchecked")
        private static List<Map<String, Object>> attachmentsOf(Map<String, Object> arguments) {
            Object value = arguments.get("attachments");
            return value instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
        }
    }
}

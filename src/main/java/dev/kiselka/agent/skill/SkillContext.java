package dev.kiselka.agent.skill;

import dev.kiselka.agent.llm.ChatMessage;

import java.util.List;
import java.util.Map;

/**
 * Контекст выполнения навыка: сессия, сообщение пользователя, аргументы,
 * распарсенные LLM (включая дозапрошенные в прошлых ходах), и история диалога.
 * Сложный навык-сервис может использовать это всё плюс любые свои бины.
 */
public record SkillContext(
        String sessionId,
        String userMessage,
        Map<String, Object> arguments,
        List<ChatMessage> history
) {

    /** Строковое значение аргумента или пустая строка, если его нет. */
    public String arg(String name) {
        Object value = arguments.get(name);
        return value == null ? "" : String.valueOf(value);
    }
}

package dev.kiselka.agent.skill;

import dev.kiselka.agent.llm.ChatMessage;

import java.util.List;
import java.util.Map;

/**
 * Контекст выполнения навыка: сообщение пользователя, аргументы,
 * распарсенные LLM, и история диалога.
 */
public record SkillContext(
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

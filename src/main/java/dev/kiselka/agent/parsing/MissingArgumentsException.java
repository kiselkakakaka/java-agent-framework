package dev.kiselka.agent.parsing;

import java.util.List;

/**
 * LLM не нашёл в сообщении пользователя обязательные аргументы навыка.
 * Оркестратор превращает это в вежливую просьбу уточнить данные.
 */
public class MissingArgumentsException extends RuntimeException {

    private final List<String> missing;

    public MissingArgumentsException(String skillName, List<String> missing) {
        super("Навык '" + skillName + "' ждёт аргументы: " + String.join(", ", missing));
        this.missing = List.copyOf(missing);
    }

    public List<String> missing() {
        return missing;
    }
}

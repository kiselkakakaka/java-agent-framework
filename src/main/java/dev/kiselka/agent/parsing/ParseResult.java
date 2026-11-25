package dev.kiselka.agent.parsing;

import java.util.List;
import java.util.Map;

/**
 * Результат извлечения аргументов: что уже собрано (включая ранее дозапрошенное)
 * и каких обязательных аргументов всё ещё не хватает. Отсутствие значений —
 * не ошибка, а нормальная часть цикла уточнения.
 */
public record ParseResult(Map<String, Object> arguments, List<String> missing) {

    public boolean isComplete() {
        return missing.isEmpty();
    }
}

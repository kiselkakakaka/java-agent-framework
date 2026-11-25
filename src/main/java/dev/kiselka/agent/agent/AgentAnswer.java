package dev.kiselka.agent.agent;

import java.util.Map;

/**
 * Ответ агента: текст для пользователя плюс мета — каким навыком
 * обработан запрос, с какой уверенностью, сколько это заняло.
 * Мета отображается в веб-чате и упрощает отладку роутинга.
 */
public record AgentAnswer(String answer, Meta meta) {

    public record Meta(
            String skill,
            String skillType,
            Double confidence,
            Map<String, Object> arguments,
            boolean clarified,
            long durationMs
    ) {
    }
}

package dev.kiselka.agent.router;

/**
 * Решение роутера: какой навык обработает запрос пользователя.
 * Значение skill = "none" означает, что ответит обычный ассистент.
 */
public record RoutingDecision(String skill, double confidence) {

    public static final RoutingDecision NONE = new RoutingDecision("none", 0.0);

    public boolean isNone() {
        return "none".equals(skill);
    }
}

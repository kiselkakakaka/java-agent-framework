package dev.kiselka.agent.router;

/**
 * Решение роутера: какой навык обработает запрос пользователя.
 * Значение skill = "none" означает, что ответит обычный ассистент.
 * Значение skill = "blocked" — сообщение остановлено защитой от инъекций,
 * до навыков и ассистента оно не доходит.
 */
public record RoutingDecision(String skill, double confidence) {

    public static final RoutingDecision NONE = new RoutingDecision("none", 0.0);

    public static final RoutingDecision BLOCKED = new RoutingDecision("blocked", 1.0);

    public boolean isNone() {
        return "none".equals(skill);
    }

    public boolean isBlocked() {
        return "blocked".equals(skill);
    }
}

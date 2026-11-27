package dev.kiselka.agent.guard;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройки защиты от prompt-инъекций: включённость, LLM-эскалация
 * и порог уверенности классификатора.
 */
@ConfigurationProperties(prefix = "agent.guard")
public record InjectionGuardProperties(
        boolean enabled,
        boolean llmCheck,
        double llmThreshold
) {
}

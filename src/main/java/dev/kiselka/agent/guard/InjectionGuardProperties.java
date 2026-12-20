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
    public InjectionGuardProperties {
        if (!Double.isFinite(llmThreshold) || llmThreshold < 0 || llmThreshold > 1) {
            throw new IllegalArgumentException("agent.guard.llm-threshold должен быть в диапазоне [0, 1]");
        }
    }
}

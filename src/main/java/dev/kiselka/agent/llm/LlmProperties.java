package dev.kiselka.agent.llm;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройки LLM: base-url, модель, ключ, таймауты.
 */
@ConfigurationProperties(prefix = "agent.llm")
public record LlmProperties(
        String baseUrl,
        String apiKey,
        String model,
        double temperature,
        int timeoutSeconds
) {
}

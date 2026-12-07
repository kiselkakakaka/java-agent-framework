package dev.kiselka.agent.llm;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройки LLM: base-url, модель, ключ, таймауты.
 *
 * @param reasoningEffort сила «размышлений» reasoning-моделей (none/low/medium/high);
 *                        null — параметр не отправляется (облачные модели и старые Ollama)
 */
@ConfigurationProperties(prefix = "agent.llm")
public record LlmProperties(
        String baseUrl,
        String apiKey,
        String model,
        double temperature,
        int timeoutSeconds,
        String reasoningEffort
) {
}

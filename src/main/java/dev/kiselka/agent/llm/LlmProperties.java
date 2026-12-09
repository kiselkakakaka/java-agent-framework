package dev.kiselka.agent.llm;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройки LLM: base-url, модель, ключ, таймауты.
 *
 * @param reasoningEffort сила «размышлений» reasoning-моделей (none/low/medium/high);
 *                        null — параметр не отправляется (облачные модели и старые Ollama)
 * @param thinkMode       управление «размышлениями» гибридных моделей (Qwen3/3.5):
 *                        off — на Ollama отправляется reasoning_effort=none (qwen3.5
 *                        игнорирует мягкий переключатель /no_think — проверено), ответы
 *                        приходят сразу, без цепочки мыслей; null/auto — модель решает сама
 */
@ConfigurationProperties(prefix = "agent.llm")
public record LlmProperties(
        String baseUrl,
        String apiKey,
        String model,
        double temperature,
        int timeoutSeconds,
        String reasoningEffort,
        String thinkMode
) {
}

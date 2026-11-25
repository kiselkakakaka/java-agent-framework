package dev.kiselka.agent.router;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройки роутера: порог уверенности и размер истории в промпте.
 */
@ConfigurationProperties(prefix = "agent.router")
public record RouterProperties(
        double confidenceThreshold,
        int historyMessages
) {
}

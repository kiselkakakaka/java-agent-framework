package dev.kiselka.agent.agent;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройки цикла уточнения: сколько раз агент может переспрашивать
 * недостающие параметры, прежде чем отменить сбор данных.
 */
@ConfigurationProperties(prefix = "agent.clarify")
public record ClarifyProperties(int maxAttempts) {
}

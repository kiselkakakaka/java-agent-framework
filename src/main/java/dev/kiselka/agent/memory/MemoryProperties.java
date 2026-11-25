package dev.kiselka.agent.memory;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройки памяти: сколько последних сообщений держать в контексте.
 */
@ConfigurationProperties(prefix = "agent.memory")
public record MemoryProperties(int maxMessages) {
}

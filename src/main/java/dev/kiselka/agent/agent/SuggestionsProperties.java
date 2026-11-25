package dev.kiselka.agent.agent;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройки саджестов: включённость и сколько подсказок генерировать.
 */
@ConfigurationProperties(prefix = "agent.suggestions")
public record SuggestionsProperties(boolean enabled, int count) {
}

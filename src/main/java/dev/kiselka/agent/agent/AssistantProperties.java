package dev.kiselka.agent.agent;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Промпт обычного ассистента — используется, когда ни один навык не подошёл.
 */
@ConfigurationProperties(prefix = "agent.assistant")
public record AssistantProperties(String systemPrompt) {
}

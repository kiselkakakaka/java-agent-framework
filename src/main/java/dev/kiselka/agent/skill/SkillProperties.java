package dev.kiselka.agent.skill;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * Промпт-навыки, объявленные в application.yml, — без единой строки Java-кода.
 */
@ConfigurationProperties(prefix = "agent.skills")
public record SkillProperties(List<PromptSkillDefinition> promptSkills) {

    public record PromptSkillDefinition(
            String name,
            String description,
            List<ParameterDefinition> parameters,
            String systemPrompt
    ) {
    }

    public record ParameterDefinition(
            String name,
            String type,
            String description,
            Boolean required,
            String example
    ) {
    }
}

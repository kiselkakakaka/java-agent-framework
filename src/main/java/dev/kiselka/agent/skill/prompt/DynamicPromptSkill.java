package dev.kiselka.agent.skill.prompt;

import dev.kiselka.agent.llm.LlmClient;
import dev.kiselka.agent.skill.SkillContext;
import dev.kiselka.agent.skill.SkillParameter;
import dev.kiselka.agent.skill.SkillProperties;

import java.util.List;
import java.util.Map;

/**
 * Промпт-навык, объявленный в application.yml: описание и схема параметров
 * приходят из конфига, системный промпт — шаблон с плейсхолдерами {имя_аргумента}.
 */
public class DynamicPromptSkill extends PromptSkill {

    private final SkillProperties.PromptSkillDefinition definition;

    public DynamicPromptSkill(SkillProperties.PromptSkillDefinition definition, LlmClient llm) {
        super(llm);
        this.definition = definition;
    }

    @Override
    public String name() {
        return definition.name();
    }

    @Override
    public String description() {
        return definition.description();
    }

    @Override
    public List<SkillParameter> parameters() {
        List<SkillProperties.ParameterDefinition> defs = definition.parameters();
        if (defs == null) {
            return List.of();
        }
        return defs.stream()
                .map(p -> new SkillParameter(
                        p.name(),
                        p.type() == null ? "string" : p.type(),
                        p.description() == null ? "" : p.description(),
                        Boolean.TRUE.equals(p.required()),
                        p.example()))
                .toList();
    }

    @Override
    protected String buildSystemPrompt(SkillContext context) {
        String prompt = definition.systemPrompt() == null ? "" : definition.systemPrompt();
        for (Map.Entry<String, Object> arg : context.arguments().entrySet()) {
            prompt = prompt.replace("{" + arg.getKey() + "}", String.valueOf(arg.getValue()));
        }
        return prompt;
    }
}

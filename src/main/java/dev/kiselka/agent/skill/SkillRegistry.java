package dev.kiselka.agent.skill;

import dev.kiselka.agent.llm.LlmClient;
import dev.kiselka.agent.skill.prompt.DynamicPromptSkill;
import dev.kiselka.agent.skill.prompt.PromptSkill;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Реестр всех навыков агента. Кодовые навыки — Spring-бины, попадают сюда
 * автоматически; промпт-навыки из application.yml превращаются в {@link DynamicPromptSkill}.
 * Точка расширения: добавление навыка = один класс или одна запись в конфиге.
 */
@Component
public class SkillRegistry {

    private static final Logger log = LoggerFactory.getLogger(SkillRegistry.class);

    private final List<Skill> skills;

    public SkillRegistry(List<Skill> beanSkills, SkillProperties properties, LlmClient llm) {
        List<Skill> all = new ArrayList<>(beanSkills);
        if (properties.promptSkills() != null) {
            properties.promptSkills().forEach(def -> all.add(new DynamicPromptSkill(def, llm)));
        }
        this.skills = List.copyOf(all);
        log.info("Реестр навыков: {} шт. -> {}", skills.size(),
                skills.stream().map(Skill::name).toList());
    }

    public List<Skill> all() {
        return skills;
    }

    public Optional<Skill> byName(String name) {
        if (name == null) {
            return Optional.empty();
        }
        return skills.stream().filter(s -> s.name().equalsIgnoreCase(name)).findFirst();
    }

    /** Список навыков в текстовом виде — подставляется в промпт роутера. */
    public String describeForRouter() {
        StringBuilder sb = new StringBuilder();
        for (Skill skill : skills) {
            sb.append("- ").append(skill.name()).append(" — ").append(skill.description());
            List<SkillParameter> params = skill.parameters();
            if (params.isEmpty()) {
                sb.append(". Параметры: нет.\n");
                continue;
            }
            sb.append(". Параметры:\n");
            for (SkillParameter p : params) {
                sb.append("    - ").append(p.name()).append(" (").append(p.type())
                        .append(", ").append(p.required() ? "ОБЯЗАТЕЛЬНЫЙ" : "необязательный")
                        .append("): ").append(p.description()).append('\n');
            }
        }
        return sb.toString();
    }

    /** Навыки в виде структур для REST API и веб-интерфейса. */
    public List<Map<String, Object>> describeForApi() {
        return skills.stream().map(skill -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("name", skill.name());
            view.put("description", skill.description());
            view.put("type", skill instanceof PromptSkill ? "prompt" : "code");
            view.put("source", skill instanceof DynamicPromptSkill ? "yaml" : "bean");
            view.put("parameters", skill.parameters().stream()
                    .map(p -> Map.<String, Object>of(
                            "name", p.name(),
                            "type", p.type(),
                            "required", p.required()))
                    .toList());
            return view;
        }).toList();
    }
}

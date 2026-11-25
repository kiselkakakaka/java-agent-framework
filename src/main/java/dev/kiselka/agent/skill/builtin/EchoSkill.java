package dev.kiselka.agent.skill.builtin;

import dev.kiselka.agent.skill.Skill;
import dev.kiselka.agent.skill.SkillContext;
import dev.kiselka.agent.skill.SkillParameter;
import dev.kiselka.agent.skill.SkillResult;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * Демо кодового навыка с обязательным аргументом: показывает полный
 * цикл LLM-парсинга — «Повтори: привет, мир» → {"text": "привет, мир"} → ответ.
 */
@Component
public class EchoSkill implements Skill {

    @Override
    public String name() {
        return "echo";
    }

    @Override
    public String description() {
        return "Повторяет указанный пользователем текст как есть (демонстрация парсинга аргументов)";
    }

    @Override
    public List<SkillParameter> parameters() {
        return List.of(SkillParameter.required("text", "string",
                "Текст, который нужно повторить"));
    }

    @Override
    public SkillResult execute(SkillContext context) {
        return SkillResult.of(context.arg("text"), Map.of("length", context.arg("text").length()));
    }
}

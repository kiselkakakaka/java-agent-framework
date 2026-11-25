package dev.kiselka.agent.skill.builtin;

import dev.kiselka.agent.skill.Skill;
import dev.kiselka.agent.skill.SkillContext;
import dev.kiselka.agent.skill.SkillParameter;
import dev.kiselka.agent.skill.SkillResult;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * Демо кодового навыка: чистая Java, LLM не нужен ни на одном шаге,
 * кроме роутинга. Показывает, что навык — это обычный бин.
 */
@Component
public class TimeSkill implements Skill {

    private static final DateTimeFormatter FORMAT =
            DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss (zzz)");

    @Override
    public String name() {
        return "time";
    }

    @Override
    public String description() {
        return "Возвращает текущую дату и время; умеет учитывать часовой пояс (IANA, например Europe/Moscow)";
    }

    @Override
    public List<SkillParameter> parameters() {
        return List.of(SkillParameter.optional("timezone", "string",
                "Часовой пояс в формате IANA, например Europe/Moscow или UTC"));
    }

    @Override
    public SkillResult execute(SkillContext context) {
        ZoneId zone;
        try {
            zone = context.arg("timezone").isBlank()
                    ? ZoneId.systemDefault()
                    : ZoneId.of(context.arg("timezone"));
        } catch (Exception e) {
            return SkillResult.plain("Не знаю такой часовой пояс: '" + context.arg("timezone")
                    + "'. Пример формата: Europe/Moscow");
        }
        ZonedDateTime now = ZonedDateTime.now(zone);
        return SkillResult.of(
                "Сейчас " + now.format(FORMAT),
                Map.of("zone", zone.getId()));
    }
}

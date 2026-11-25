package dev.kiselka.agent.skill.builtin;

import dev.kiselka.agent.skill.Skill;
import dev.kiselka.agent.skill.SkillContext;
import dev.kiselka.agent.skill.SkillParameter;
import dev.kiselka.agent.skill.SkillResult;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * Демо навыка-сервиса с несколькими обязательными параметрами:
 * агент соберёт все данные через дозапросы за несколько ходов,
 * после чего здесь сработает «бизнес-логика» (заглушка).
 */
@Component
public class DemoOrderSkill implements Skill {

    @Override
    public String name() {
        return "demo-order";
    }

    @Override
    public String description() {
        return "Оформляет демо-заявку на продукт: собирает имя, контакт и интересующий раздел "
                + "(демонстрация дозапросов: данные можно называть в несколько сообщений)";
    }

    @Override
    public List<SkillParameter> parameters() {
        return List.of(
                SkillParameter.required("name", "string", "Имя пользователя", "Клим"),
                SkillParameter.required("contact", "string",
                        "Контакт для связи: telegram или email", "@kiselka"),
                SkillParameter.required("topic", "string",
                        "Какой раздел продукта интересует", "бэкенд на Spring Boot"));
    }

    @Override
    public SkillResult execute(SkillContext context) {
        // Здесь место для настоящего сервиса: проверка лимитов, запись в БД,
        // вызов внешнего API — бин может инжектить любые зависимости.
        String confirmation = "Заявка принята ✅\n"
                + "Имя: " + context.arg("name") + "\n"
                + "Контакт: " + context.arg("contact") + "\n"
                + "Раздел: " + context.arg("topic") + "\n"
                + "Мы свяжемся с тобой по указанному контакту.";
        return SkillResult.of(confirmation, Map.of("order", "demo"));
    }
}

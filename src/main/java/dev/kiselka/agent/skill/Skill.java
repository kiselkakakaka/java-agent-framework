package dev.kiselka.agent.skill;

import java.util.List;

/**
 * Навык агента — единый контракт и для кодовых, и для промпт-навыков.
 * <p>
 * Кодовый навык: implements {@link Skill} + {@code @Component} — попадает в реестр автоматически.
 * Промпт-навык: extends {@link dev.kiselka.agent.skill.prompt.PromptSkill} или запись в application.yml.
 */
public interface Skill {

    /** Уникальный идентификатор навыка, по нему роутер ссылается на навык. */
    String name();

    /** Человекочитаемое описание — по нему LLM решает, подходит ли навык. */
    String description();

    /** Схема аргументов — по ней LLM извлекает значения из сообщения пользователя. */
    List<SkillParameter> parameters();

    /** Выполнение навыка. Аргументы уже извлечены и провалидированы парсером. */
    SkillResult execute(SkillContext context);
}

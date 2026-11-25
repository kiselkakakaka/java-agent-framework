package dev.kiselka.agent.skill;

/**
 * Описание одного аргумента навыка: имя, тип, пояснение для LLM и обязательность.
 */
public record SkillParameter(String name, String type, String description, boolean required) {

    public static SkillParameter required(String name, String type, String description) {
        return new SkillParameter(name, type, description, true);
    }

    public static SkillParameter optional(String name, String type, String description) {
        return new SkillParameter(name, type, description, false);
    }
}

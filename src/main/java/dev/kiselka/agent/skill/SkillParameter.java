package dev.kiselka.agent.skill;

/**
 * Описание одного аргумента навыка: имя, тип, пояснение для LLM,
 * обязательность и пример значения — из примера собираются чипы-подсказки
 * в уточняющих вопросах агента.
 */
public record SkillParameter(String name, String type, String description, boolean required, String example) {

    public static SkillParameter required(String name, String type, String description) {
        return new SkillParameter(name, type, description, true, null);
    }

    public static SkillParameter required(String name, String type, String description, String example) {
        return new SkillParameter(name, type, description, true, example);
    }

    public static SkillParameter optional(String name, String type, String description) {
        return new SkillParameter(name, type, description, false, null);
    }

    public static SkillParameter optional(String name, String type, String description, String example) {
        return new SkillParameter(name, type, description, false, example);
    }
}

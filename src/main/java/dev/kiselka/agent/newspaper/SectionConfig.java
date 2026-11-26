package dev.kiselka.agent.newspaper;

import java.util.Map;

/**
 * Настройка одной рубрики газеты (строка таблицы newspaper_section):
 * идентификатор совпадает с {@code SectionCollector.sectionId()},
 * params — параметры сборщика (например, город для погоды).
 */
public record SectionConfig(String id, String title, boolean enabled, Map<String, String> params) {
}

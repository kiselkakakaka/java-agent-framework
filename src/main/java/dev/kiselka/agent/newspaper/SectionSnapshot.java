package dev.kiselka.agent.newspaper;

import java.time.Instant;

/**
 * Снимок данных одной рубрики на момент сбора. ok=false означает,
 * что сборщик упал — в выпуск рубрика идёт с честной пометкой,
 * а не молча пропадает.
 */
public record SectionSnapshot(String sectionId, String title, boolean ok, String body, Instant collectedAt) {

    public static SectionSnapshot ok(String sectionId, String title, String body, Instant at) {
        return new SectionSnapshot(sectionId, title, true, body, at);
    }

    public static SectionSnapshot error(String sectionId, String title, String problem, Instant at) {
        return new SectionSnapshot(sectionId, title, false, "Данные не поступили: " + problem, at);
    }
}

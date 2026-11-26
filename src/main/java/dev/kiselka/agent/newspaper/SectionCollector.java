package dev.kiselka.agent.newspaper;

import java.time.Instant;
import java.util.Map;

/**
 * Сборщик данных одной рубрики газеты. Точка расширения: новый сборщик —
 * один Spring-бин, реализующий этот интерфейс; в реестр попадает автоматически,
 * в чате рубрика становится доступна по своим ключевым словам.
 * <p>
 * Сборщики не должны ронять выпуск: любые сетевые/парсинговые проблемы
 * выбрасываются наверх — {@link NewspaperService} поймает их и запишет
 * в снимок со статусом error, газета всё равно выйдет.
 */
public interface SectionCollector {

    /** Идентификатор рубрики: латиницей, совпадает с ключом в БД (weather, news, currency...). */
    String sectionId();

    /** Человекочитаемое имя рубрики для газеты и ответов агенту. */
    String title();

    /** Что умеет сборщик и откуда данные — для подсказок агенту и README. */
    String describe();

    /** Собрать свежие данные. params берутся из настройки рубрики в БД. */
    SectionSnapshot collect(Map<String, String> params) throws Exception;

    /** Удобный хелпер: снимок «на сейчас». */
    default SectionSnapshot ok(String body) {
        return SectionSnapshot.ok(sectionId(), title(), body, Instant.now());
    }
}

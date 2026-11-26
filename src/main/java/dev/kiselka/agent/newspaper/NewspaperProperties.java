package dev.kiselka.agent.newspaper;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройки навыка «Утренняя газета»: расписания сбора и выпуска, печать,
 * параметры встроенных сборщиков (погода, новости, валюты).
 */
@ConfigurationProperties(prefix = "agent.newspaper")
public record NewspaperProperties(
        boolean enabled,
        /** Cron сбора данных днём, например «0 15 * * * *» — каждый час в :15 */
        String collectCron,
        /** Cron утреннего выпуска, например «0 30 7 * * *» — в 07:30 */
        String printCron,
        /** Собрать данные сразу при старте приложения */
        boolean collectOnStartup,
        /** Печать: auto | jps | command | off */
        String printMode,
        /** Имя принтера; пусто — принтер по умолчанию */
        String printerName,
        /** Шаблон команды печати с плейсхолдером {file}, например «lp -d Office {file}» */
        String printCommand,
        /** Город по умолчанию для рубрики погоды */
        String defaultCity,
        /** RSS-лента новостей по умолчанию */
        String newsFeedUrl,
        /** Сколько новостей брать в выпуск */
        int newsItems,
        /** Валюты через запятую для рубрики курсов */
        String currencies
) {
}

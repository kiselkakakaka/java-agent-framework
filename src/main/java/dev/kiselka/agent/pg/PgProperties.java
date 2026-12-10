package dev.kiselka.agent.pg;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройки встроенного PostgreSQL: binaries лежат в jar, сервер поднимается
 * при каждом старте приложения. Отключается agent.postgres.enabled=false —
 * тогда DataSource берёт spring.datasource.url (внешний PG или файловая H2).
 * В тестовых профилях свойства могут быть не заданы вовсе — валидация
 * выполняется в {@link PgLauncher#start()} только при включённом режиме.
 *
 * @param enabled поднимать собственный PostgreSQL при старте приложения
 * @param port    базовый порт сервера; если занят — берётся следующий свободный
 * @param dataDir корень данных: pgdata (кластер), home (binaries), postgres.log
 * @param dbName  имя базы приложения (создаётся при первом старте)
 * @param user    суперпользователь кластера (аутентификация trust — только localhost)
 */
@ConfigurationProperties(prefix = "agent.postgres")
public record PgProperties(
        boolean enabled,
        int port,
        String dataDir,
        String dbName,
        String user
) {
}

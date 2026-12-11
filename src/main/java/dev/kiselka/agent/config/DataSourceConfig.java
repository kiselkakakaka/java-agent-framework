package dev.kiselka.agent.config;

import com.zaxxer.hikari.HikariDataSource;
import dev.kiselka.agent.pg.PgLauncher;
import dev.kiselka.agent.pg.PgProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;

import javax.sql.DataSource;

/**
 * Единственный DataSource приложения. При agent.postgres.enabled=true адрес
 * берётся у {@link PgLauncher}: встроенный PostgreSQL обязан подняться ДО
 * первого подключения пула — @DependsOn("pgLauncher") гарантирует порядок,
 * иначе Liquibase уйдёт в refused connection.
 * При enabled=false (тесты, внешний PostgreSQL, файловая H2) — обычные
 * свойства spring.datasource.* из активного профиля.
 */
@Configuration
public class DataSourceConfig {

    @Bean
    @Primary
    @DependsOn("pgLauncher")
    public DataSource dataSource(PgLauncher pg, PgProperties props, Environment env) {
        HikariDataSource ds = new HikariDataSource();
        if (props.enabled()) {
            ds.setJdbcUrl(pg.jdbcUrl());
            ds.setUsername(props.user());
            ds.setPassword("");
        } else {
            ds.setJdbcUrl(env.getProperty("spring.datasource.url"));
            ds.setUsername(env.getProperty("spring.datasource.username"));
            ds.setPassword(env.getProperty("spring.datasource.password", ""));
        }
        ds.setMaximumPoolSize(8);
        ds.setPoolName("kiselka-agent");
        // Мёртвая встроенная БД не должна подвешивать ход на дефолтные 30 с:
        // короткий таймаут — и оркестратор сразу отдаёт дружелюбный ответ
        ds.setConnectionTimeout(5_000);
        ds.setValidationTimeout(3_000);
        return ds;
    }
}

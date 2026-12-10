package dev.kiselka.agent.profile;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

/**
 * Профиль пользователя в PostgreSQL (таблица user_profile, строка id=1 —
 * локальный агент обслуживает одного человека за этим ПК). Переживает
 * перезапуск: спросив один раз, агент больше не беспокоит пользователя.
 * Пустые поля при апсерте не затирают уже сохранённые значения.
 */
@Component
public class UserProfileService {

    private final JdbcTemplate jdbc;

    public UserProfileService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<UserProfile> get() {
        List<UserProfile> rows = jdbc.query(
                "SELECT city, likes, dislikes, updated_at FROM user_profile WHERE id = 1",
                (rs, i) -> new UserProfile(
                        rs.getString("city"),
                        rs.getString("likes"),
                        rs.getString("dislikes"),
                        toInstant(rs.getTimestamp("updated_at"))));
        return rows.stream().findFirst();
    }

    /** Вопрос о вкусе задан — больше не спрашиваем, даже если пользователь не ответил. */
    public void markAsked() {
        int updated = jdbc.update("UPDATE user_profile SET asked = true, "
                + "updated_at = CURRENT_TIMESTAMP WHERE id = 1");
        if (updated == 0) {
            jdbc.update("INSERT INTO user_profile (id, asked) VALUES (1, true)");
        }
    }

    /** Апсерт профиля: непустые значения сохраняются, пустые не затирают старые. */
    public void save(String city, String likes, String dislikes) {
        boolean hasSomething = (city != null && !city.isBlank())
                || (likes != null && !likes.isBlank())
                || (dislikes != null && !dislikes.isBlank());
        if (!hasSomething) {
            return;
        }
        int updated = jdbc.update(
                "UPDATE user_profile SET "
                        + "city = COALESCE(NULLIF(?, ''), city), "
                        + "likes = COALESCE(NULLIF(?, ''), likes), "
                        + "dislikes = COALESCE(NULLIF(?, ''), dislikes), "
                        + "updated_at = CURRENT_TIMESTAMP WHERE id = 1",
                city, likes, dislikes);
        if (updated == 0) {
            // строки нет: создаём профиль со всеми заданными полями
            jdbc.update(
                    "INSERT INTO user_profile (id, city, likes, dislikes, asked) VALUES (1, ?, ?, ?, true)",
                    blankToNull(city), blankToNull(likes), blankToNull(dislikes));
        }
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private java.time.Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}

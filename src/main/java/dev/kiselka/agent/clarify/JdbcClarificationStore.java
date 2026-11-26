package dev.kiselka.agent.clarify;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Незавершённые уточнения в PostgreSQL (таблица clarification): дозапрос
 * переживает перезапуск приложения. На сессию — одна активная запись,
 * собранные аргументы хранятся JSON-ом (на Postgres — JSONB).
 */
@Component
public class JdbcClarificationStore implements ClarificationStore {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public JdbcClarificationStore(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    public Optional<PendingClarification> get(String sessionId) {
        List<PendingClarification> found = jdbc.query(
                "SELECT session_id, skill_name, original_message, collected, attempts, confidence "
                        + "FROM clarification WHERE session_id = ?",
                (rs, i) -> new PendingClarification(
                        rs.getString("session_id"),
                        rs.getString("skill_name"),
                        rs.getString("original_message"),
                        readCollected(rs.getString("collected")),
                        rs.getInt("attempts"),
                        rs.getDouble("confidence")),
                sessionId);
        return found.stream().findFirst();
    }

    @Override
    public void save(PendingClarification pending) {
        String collected = writeCollected(pending.collected());
        int updated = jdbc.update(
                "UPDATE clarification SET skill_name = ?, original_message = ?, collected = ?, "
                        + "attempts = ?, confidence = ?, updated_at = CURRENT_TIMESTAMP "
                        + "WHERE session_id = ?",
                pending.skillName(), pending.originalMessage(), collected,
                pending.attempts(), pending.confidence(), pending.sessionId());
        if (updated == 0) {
            jdbc.update(
                    "INSERT INTO clarification (session_id, skill_name, original_message, collected, "
                            + "attempts, confidence) VALUES (?, ?, ?, ?, ?, ?)",
                    pending.sessionId(), pending.skillName(), pending.originalMessage(),
                    collected, pending.attempts(), pending.confidence());
        }
    }

    @Override
    public void clear(String sessionId) {
        jdbc.update("DELETE FROM clarification WHERE session_id = ?", sessionId);
    }

    private String writeCollected(Map<String, Object> collected) {
        try {
            return mapper.writeValueAsString(collected == null ? Map.of() : collected);
        } catch (Exception e) {
            throw new IllegalStateException("Не сериализовал собранные аргументы: " + e.getMessage(), e);
        }
    }

    private Map<String, Object> readCollected(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return mapper.readValue(json, new TypeReference<>() {
            });
        } catch (Exception e) {
            return Map.of();
        }
    }
}

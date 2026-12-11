package dev.kiselka.agent.trace;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.kiselka.agent.agent.AgentAnswer;
import dev.kiselka.agent.db.DbHealth;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Types;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Трейс роутинга: каждый ход записывается в таблицу routing_trace — видно,
 * куда ушло сообщение (навык / ассистент / ошибка), с какой уверенностью,
 * какими аргументами, что предложено в саджестах и сколько это заняло.
 * Сбой записи трейса не ломает основной ответ.
 */
@Component
public class RoutingTraceRecorder {

    private static final Logger log = LoggerFactory.getLogger(RoutingTraceRecorder.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public RoutingTraceRecorder(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public void record(String sessionId, String userMessage, AgentAnswer answer) {
        if (DbHealth.isDown()) {
            return;
        }
        try {
            AgentAnswer.Meta m = answer.meta();
            jdbc.update(
                    "INSERT INTO routing_trace (session_id, user_message, skill_name, skill_type, "
                            + "confidence, arguments, missing, suggestions, clarified, cancelled, duration_ms) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    ps -> {
                        ps.setString(1, sessionId);
                        ps.setString(2, userMessage);
                        ps.setString(3, m.skill());
                        ps.setString(4, m.skillType());
                        if (m.confidence() == null) {
                            ps.setNull(5, Types.NUMERIC);
                        } else {
                            ps.setDouble(5, m.confidence());
                        }
                        ps.setString(6, json(m.arguments()));
                        ps.setString(7, json(m.missing()));
                        ps.setString(8, json(m.suggestions()));
                        ps.setBoolean(9, m.clarified());
                        ps.setBoolean(10, m.cancelled());
                        ps.setLong(11, m.durationMs());
                    });
            DbHealth.markUp();
        } catch (Exception e) {
            DbHealth.markDown();
            log.warn("Не записал трейс роутинга: {}", e.getMessage());
        }
    }

    /** Последние записи трейса сессии; JSON-колонки парсятся обратно в объекты. */
    public List<Map<String, Object>> recent(String sessionId, int limit) {
        return jdbc.query(
                "SELECT id, session_id, user_message, skill_name, skill_type, confidence, arguments, "
                        + "missing, suggestions, clarified, cancelled, duration_ms, created_at "
                        + "FROM routing_trace WHERE session_id = ? ORDER BY id DESC LIMIT ?",
                (rs, i) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getLong("id"));
                    row.put("sessionId", rs.getString("session_id"));
                    row.put("userMessage", rs.getString("user_message"));
                    row.put("skill", rs.getString("skill_name"));
                    row.put("skillType", rs.getString("skill_type"));
                    row.put("confidence", rs.getObject("confidence") == null
                            ? null : rs.getDouble("confidence"));
                    row.put("arguments", parse(rs.getString("arguments")));
                    row.put("missing", parse(rs.getString("missing")));
                    row.put("suggestions", parse(rs.getString("suggestions")));
                    row.put("clarified", rs.getBoolean("clarified"));
                    row.put("cancelled", rs.getBoolean("cancelled"));
                    row.put("durationMs", rs.getObject("duration_ms") == null
                            ? null : rs.getLong("duration_ms"));
                    row.put("createdAt", String.valueOf(rs.getObject("created_at")));
                    return row;
                },
                sessionId, Math.max(1, limit));
    }

    private String json(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            return null;
        }
    }

    private Object parse(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return mapper.readValue(json, Object.class);
        } catch (Exception e) {
            return null;
        }
    }
}

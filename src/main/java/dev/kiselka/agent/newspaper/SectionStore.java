package dev.kiselka.agent.newspaper;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Хранилище газеты в PostgreSQL: подписка на рубрики (newspaper_section),
 * снимки данных (newspaper_section_data) и выпуски (newspaper_issue).
 * Схему создаёт миграция db/changelog/002-create-newspaper-tables.xml.
 */
@Component
public class SectionStore {

    private static final Logger log = LoggerFactory.getLogger(SectionStore.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public SectionStore(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    // ---------- рубрики (подписка) ----------

    /** Создать или обновить рубрику: включённость и параметры подставляются целиком.
     * Апсерт сделан через UPDATE→INSERT (без ON CONFLICT) — работает и на H2, и на PostgreSQL. */
    public void upsertSection(String id, String title, boolean enabled, Map<String, String> params) {
        String paramsJson = json(params);
        int updated = jdbc.update(
                "UPDATE newspaper_section SET title = ?, enabled = ?, params = ?, "
                        + "updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                title, enabled, paramsJson, id);
        if (updated == 0) {
            jdbc.update("INSERT INTO newspaper_section (id, title, enabled, params) VALUES (?, ?, ?, ?)",
                    id, title, enabled, paramsJson);
        }
        log.info("Рубрика '{}' ({}) обновлена: enabled={}, params={}", title, id, enabled, params);
    }

    /** Гарантировать наличие рубрики, не трогая её настройки (для дефолтов при старте). */
    public void ensureSection(String id, String title) {
        int updated = jdbc.update("UPDATE newspaper_section SET title = ? WHERE id = ?", title, id);
        if (updated == 0) {
            jdbc.update("INSERT INTO newspaper_section (id, title, enabled) VALUES (?, ?, true)",
                    id, title);
        }
    }

    public Optional<SectionConfig> section(String id) {
        List<SectionConfig> rows = jdbc.query("""
                SELECT id, title, enabled, params FROM newspaper_section WHERE id = ?
                """, this::mapSection, id);
        return rows.stream().findFirst();
    }

    public List<SectionConfig> enabledSections() {
        return jdbc.query(
                "SELECT id, title, enabled, params FROM newspaper_section WHERE enabled = true ORDER BY id",
                this::mapSection);
    }

    public List<SectionConfig> allSections() {
        return jdbc.query(
                "SELECT id, title, enabled, params FROM newspaper_section ORDER BY id",
                this::mapSection);
    }

    public int sectionCount() {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM newspaper_section", Integer.class);
        return count == null ? 0 : count;
    }

    // ---------- снимки данных ----------

    public void saveSnapshot(String sectionId, boolean ok, String payload) {
        jdbc.update("INSERT INTO newspaper_section_data (section_id, status, payload) VALUES (?, ?, ?)",
                sectionId, ok ? "ok" : "error", payload);
    }

    public Optional<SectionSnapshot> latestSnapshot(String sectionId) {
        List<SectionSnapshot> rows = jdbc.query("""
                SELECT section_id, status, payload, collected_at
                FROM newspaper_section_data
                WHERE section_id = ?
                ORDER BY collected_at DESC, id DESC
                LIMIT 1
                """, (rs, i) -> {
            boolean ok = "ok".equals(rs.getString("status"));
            Instant at = toInstant(rs.getTimestamp("collected_at"));
            String payload = rs.getString("payload");
            return ok
                    ? SectionSnapshot.ok(rs.getString("section_id"), "", payload, at)
                    : SectionSnapshot.error(rs.getString("section_id"), "", payload, at);
        }, sectionId);
        return rows.stream().findFirst();
    }

    public Optional<Instant> lastCollected(String sectionId) {
        List<Timestamp> rows = jdbc.query(
                "SELECT MAX(collected_at) FROM newspaper_section_data WHERE section_id = ?",
                (rs, i) -> rs.getTimestamp(1), sectionId);
        return rows.stream().findFirst().flatMap(t -> Optional.ofNullable(toInstant(t)));
    }

    // ---------- выпуски ----------

    /** Выпуск на дату: одна строка в день, повторная сборка перезаписывает её. */
    public void saveIssue(LocalDate date, String sections, String content, String html) {
        int updated = jdbc.update(
                "UPDATE newspaper_issue SET sections = ?, content = ?, content_html = ?, "
                        + "created_at = CURRENT_TIMESTAMP WHERE issue_date = ?",
                sections, content, html, date);
        if (updated == 0) {
            jdbc.update("INSERT INTO newspaper_issue (issue_date, sections, content, content_html) "
                    + "VALUES (?, ?, ?, ?)", date, sections, content, html);
        }
        log.info("Выпуск газеты на {} сохранён, рубрики: {}", date, sections);
    }

    public Optional<IssueRecord> issueByDate(LocalDate date) {
        List<IssueRecord> rows = jdbc.query(
                "SELECT id, issue_date, sections, content, content_html, printed, print_status, "
                        + "created_at, printed_at FROM newspaper_issue WHERE issue_date = ?",
                this::mapIssue, date);
        return rows.stream().findFirst();
    }

    public Optional<IssueRecord> latestIssue() {
        List<IssueRecord> rows = jdbc.query(
                "SELECT id, issue_date, sections, content, content_html, printed, print_status, "
                        + "created_at, printed_at FROM newspaper_issue ORDER BY issue_date DESC LIMIT 1",
                this::mapIssue);
        return rows.stream().findFirst();
    }

    public void markPrinted(long issueId, String printStatus) {
        jdbc.update("UPDATE newspaper_issue SET printed = true, printed_at = CURRENT_TIMESTAMP, "
                        + "print_status = ? WHERE id = ?",
                printStatus, issueId);
    }

    // ---------- служебное ----------

    private SectionConfig mapSection(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new SectionConfig(
                rs.getString("id"),
                rs.getString("title"),
                rs.getBoolean("enabled"),
                parseParams(rs.getString("params")));
    }

    private IssueRecord mapIssue(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        Timestamp printedAt = rs.getTimestamp("printed_at");
        return new IssueRecord(
                rs.getLong("id"),
                rs.getDate("issue_date").toLocalDate(),
                rs.getString("sections"),
                rs.getString("content"),
                rs.getString("content_html"),
                rs.getBoolean("printed"),
                rs.getString("print_status"),
                toInstant(rs.getTimestamp("created_at")));
    }

    private Map<String, String> parseParams(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, String> parsed = mapper.readValue(json,
                    new TypeReference<LinkedHashMap<String, String>>() {
                    });
            Map<String, String> params = new LinkedHashMap<>();
            parsed.forEach(params::putIfAbsent);
            return params;
        } catch (Exception e) {
            log.warn("Не разобрал параметры рубрики '{}': {}", json, e.getMessage());
            return Map.of();
        }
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

    private Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}

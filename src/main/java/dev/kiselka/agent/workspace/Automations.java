package dev.kiselka.agent.workspace;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class Automations {
    private final JdbcTemplate db;
    private final PersonalData data;

    public Automations(JdbcTemplate db, PersonalData data) {
        this.db = db;
        this.data = data;
    }

    public record Request(String action, String text, String trigger, String cron, String zone, Long at) {}
    public record Job(long id, String action, String text, String trigger, String cron, String zone, Long next,
                      boolean enabled) {}
    public record Run(long id, long jobId, String task, String state, Long finished, String result, boolean seen) {}

    static final RowMapper<Job> JOB = (r, n) -> new Job(r.getLong("id"), r.getString("action_type"),
            r.getString("instruction"), r.getString("schedule_type"), r.getString("cron_spec"),
            r.getString("zone_id"), r.getObject("next_ms", Long.class), r.getBoolean("enabled"));

    static long next(String cron, String zone, long now) {
        try {
            if (cron == null || cron.length() > 120 || !cron.startsWith("0 ")) throw new IllegalArgumentException();
            var date = CronExpression.parse(cron).next(Instant.ofEpochMilli(now).atZone(ZoneId.of(zone)));
            if (date == null) throw new IllegalArgumentException();
            return date.toInstant().toEpochMilli();
        } catch (IllegalArgumentException | DateTimeException e) {
            throw new IllegalArgumentException("Проверьте расписание и часовой пояс. Минимальный интервал — минута.");
        }
    }

    public Job create(String owner, Request req) {
        String text = data.checked(req.text(), 500);
        String zone = req.zone() == null || req.zone().isBlank() ? ZoneId.systemDefault().getId() : req.zone();
        if (zone.length() > 80 || !ZoneId.getAvailableZoneIds().contains(zone) && !zone.equals("UTC")) {
            throw new IllegalArgumentException("Неизвестный часовой пояс");
        }
        if (req.action() == null || !Set.of("REMINDER", "PROMPT", "SEARCH", "SUMMARY").contains(req.action())) {
            throw new IllegalArgumentException("Неизвестное действие");
        }
        if ("PROMPT".equals(req.action()) && !data.useModel()) {
            throw new IllegalArgumentException("Для задания ИИ нужна локальная модель или разрешение на облачную модель");
        }
        String trigger = req.trigger();
        if (trigger == null || !Set.of("ONCE", "CRON", "UPLOAD").contains(trigger)
                || trigger.equals("UPLOAD") != req.action().equals("SUMMARY")) {
            throw new IllegalArgumentException("Для новой загрузки доступна только обработка загруженного документа");
        }
        long now = System.currentTimeMillis();
        Long due = null;
        if (trigger.equals("ONCE")) {
            if (req.at() == null || req.at() <= now) throw new IllegalArgumentException("Выберите время в будущем");
            due = req.at();
        } else if (trigger.equals("CRON")) {
            due = next(req.cron(), zone, now);
        }
        if (jobs(owner).size() >= 50) throw new IllegalArgumentException("Достигнут лимит в 50 заданий");
        long id = PersonalData.insert(db, """
                INSERT INTO personal_job(owner_id, action_type, instruction, schedule_type, cron_spec, zone_id, next_ms)
                VALUES(?,?,?,?,?,?,?)
                """, owner, req.action(), text, trigger, trigger.equals("CRON") ? req.cron() : null, zone, due);
        return job(owner, id);
    }

    public List<Job> jobs(String owner) {
        return db.query("SELECT * FROM personal_job WHERE owner_id=? ORDER BY id DESC", JOB, owner);
    }

    private Job job(String owner, long id) {
        return db.query("SELECT * FROM personal_job WHERE owner_id=? AND id=?", JOB, owner, id).stream()
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Задание не найдено"));
    }

    @Transactional
    public void enable(String owner, long id, boolean enabled) {
        Job job = job(owner, id);
        Long next = job.next();
        if (enabled && job.trigger().equals("CRON")) next = next(job.cron(), job.zone(), System.currentTimeMillis());
        if (enabled && job.trigger().equals("ONCE") && (next == null || next <= System.currentTimeMillis())) {
            throw new IllegalArgumentException("Срок прошёл. Создайте новое задание.");
        }
        PersonalData.requireRow(db.update("UPDATE personal_job SET enabled=?, next_ms=? WHERE owner_id=? AND id=?",
                enabled, next, owner, id));
        if (!enabled) db.update("DELETE FROM personal_run WHERE job_id=? AND state='QUEUED'", id);
    }

    public void delete(String owner, long id) {
        PersonalData.requireRow(db.update("DELETE FROM personal_job WHERE owner_id=? AND id=?", owner, id));
    }

    public void runNow(String owner, long id) {
        Job job = job(owner, id);
        if (job.trigger().equals("UPLOAD")) throw new IllegalArgumentException("Загрузите новый документ");
        enqueue(id, System.currentTimeMillis(), "manual-" + UUID.randomUUID());
    }

    private void enqueue(long id, long time, String key) {
        db.update("INSERT INTO personal_run(job_id, due_ms, run_key, state) VALUES(?,?,?,'QUEUED')", id, time, key);
    }

    // Перенос срока и добавление запуска фиксируются одной транзакцией.
    // После сна компьютера делаем один пропущенный запуск, без лавины повторов.
    @Transactional
    public void schedule(long now) {
        List<Job> jobs = db.query("""
                SELECT * FROM personal_job WHERE enabled=TRUE AND next_ms<=?
                ORDER BY next_ms,id LIMIT 100
                """, JOB, now);
        for (Job job : jobs) {
            boolean repeat = job.trigger().equals("CRON");
            Long next = repeat ? next(job.cron(), job.zone(), now) : null;
            int won = db.update("""
                    UPDATE personal_job SET next_ms=?, enabled=? WHERE id=? AND enabled=TRUE AND next_ms=?
                    """, next, repeat, job.id(), job.next());
            if (won == 1) enqueue(job.id(), job.next(), "due-" + job.next());
        }
    }

    public List<Run> runs(String owner) {
        return db.query("""
                SELECT r.id,r.job_id,j.instruction,r.state,r.finished_ms,r.result_text,r.seen
                FROM personal_run r JOIN personal_job j ON r.job_id=j.id
                WHERE j.owner_id=? ORDER BY r.id DESC LIMIT 50
                """, (r, n) -> new Run(r.getLong(1), r.getLong(2), r.getString(3), r.getString(4),
                r.getObject(5, Long.class), r.getString(6), r.getBoolean(7)), owner);
    }

    public void seen(String owner, long id) {
        PersonalData.requireRow(db.update("""
                UPDATE personal_run SET seen=TRUE WHERE id=? AND finished_ms IS NOT NULL AND
                job_id IN (SELECT id FROM personal_job WHERE owner_id=?)
                """, id, owner));
    }
}

package dev.kiselka.agent.workspace;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class JobWorker {
    private static final Logger log = LoggerFactory.getLogger(JobWorker.class);
    private final Automations jobs;
    private final JdbcTemplate db;
    private final PersonalData data;
    private final Library library;
    private final AtomicBoolean busy = new AtomicBoolean();

    public JobWorker(Automations jobs, JdbcTemplate db, PersonalData data, Library library) {
        this.jobs = jobs;
        this.db = db;
        this.data = data;
        this.library = library;
    }

    @Scheduled(fixedDelayString = "${agent.workspace.poll-ms:10000}",
            initialDelayString = "${agent.workspace.poll-ms:10000}")
    public void tick() {
        jobs.schedule(System.currentTimeMillis());
        drain(true);
        // Долгая генерация не должна задерживать напоминания и другие планировщики.
        if (busy.compareAndSet(false, true)) {
            Thread.startVirtualThread(() -> {
                try {
                    drain(false);
                } finally {
                    busy.set(false);
                }
            });
        }
    }

    private record Pending(long id, long job, Long file, String owner, String action, String text, int attempts) {}

    void drain(boolean reminders) {
        String mode = reminders ? "j.action_type='REMINDER'" : "j.action_type<>'REMINDER'";
        var queue = db.query("""
                SELECT r.id,r.job_id,r.file_id,j.owner_id,j.action_type,j.instruction,r.attempts
                FROM personal_run r JOIN personal_job j ON r.job_id=j.id
                WHERE (r.state='QUEUED' OR (r.state='RUNNING' AND r.lease_ms<?)) AND
                """ + mode + " ORDER BY r.id LIMIT 50",
                (r, n) -> new Pending(r.getLong(1), r.getLong(2), r.getObject(3, Long.class),
                        r.getString(4), r.getString(5), r.getString(6), r.getInt(7)), System.currentTimeMillis());
        for (var run : queue) {
            long now = System.currentTimeMillis();
            int claimed = db.update("""
                    UPDATE personal_run SET state='RUNNING', lease_ms=?, attempts=attempts+1
                    WHERE id=? AND attempts=? AND (state='QUEUED' OR (state='RUNNING' AND lease_ms<?))
                    """, now + Duration.ofMinutes(15).toMillis(), run.id(), run.attempts(), now);
            if (claimed == 0) continue;
            String result;
            String state = "DONE";
            try {
                if (run.attempts() >= 3) throw new IllegalStateException("Исчерпаны попытки восстановления");
                result = switch (run.action()) {
                    case "REMINDER" -> run.text();
                    case "PROMPT" -> data.generate(run.text(), data.context(run.owner(), run.text()));
                    case "SEARCH" -> library.ask(run.owner(), null, run.text(), false).formatted();
                    case "SUMMARY" -> library.ask(run.owner(), run.file(), run.text(), true).formatted();
                    default -> throw new IllegalStateException();
                };
            } catch (RuntimeException e) {
                log.warn("Ошибка задания {} ({})", run.job(), e.getClass().getSimpleName());
                state = "FAILED";
                result = "Задание не выполнено. Проверьте доступность данных и модели.";
            }
            db.update("""
                    UPDATE personal_run SET state=?, finished_ms=?, result_text=?, lease_ms=NULL
                    WHERE id=? AND state='RUNNING' AND attempts=?
                    """, state, System.currentTimeMillis(), result, run.id(), run.attempts() + 1);
            db.update("""
                    DELETE FROM personal_run WHERE job_id=? AND finished_ms IS NOT NULL AND id NOT IN
                    (SELECT id FROM personal_run WHERE job_id=? AND finished_ms IS NOT NULL ORDER BY id DESC LIMIT 50)
                    """, run.job(), run.job());
        }
    }
}

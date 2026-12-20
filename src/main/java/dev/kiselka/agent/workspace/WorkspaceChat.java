package dev.kiselka.agent.workspace;

import org.springframework.stereotype.Service;

import java.time.*;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Только явные команды пользователя. Модель не создаёт и не изменяет задания или записи. */
@Service
public class WorkspaceChat {
    private static final Pattern SAVE = Pattern.compile("(?iu)^запомни(?:,? что)?[: ,]+(.+)$", Pattern.DOTALL);
    private static final Pattern EDIT = Pattern.compile("(?iu)^измени запись #?(\\d{1,15})[: ]+(.+)$", Pattern.DOTALL);
    private static final Pattern CHANGE = Pattern.compile(
            "(?iu)^(забудь|удали документ|удали задачу|приостанови задачу|возобнови задачу|запусти задачу) #?(\\d{1,15})$");
    private static final Pattern ASK = Pattern.compile(
            "(?iu)^(?:по документу|спроси документ) #?(\\d{1,15})[: ]+(.+)$", Pattern.DOTALL);
    private static final Pattern SUMMARY = Pattern.compile("(?iu)^перескажи документ #?(\\d{1,15})$");
    private static final Pattern SEARCH = Pattern.compile(
            "(?iu)^(?:найди в документах|по документам|ищи в документах)[: ]+(.+)$", Pattern.DOTALL);
    private static final Pattern LATER = Pattern.compile(
            "(?iu)^напомни(?: мне)? через (\\d{1,5}) (минут\\p{L}*|мин|час\\p{L}*)[ ,:]+(.+)$");
    private static final Pattern REPEAT = Pattern.compile(
            "(?iu)^(?:(?:напомни|напоминай)(?: мне)? )?(каждый день|каждое утро|каждый вечер|ежедневно|по будням|каждый понедельник|каждый вторник|каждую среду|каждый четверг|каждую пятницу|каждую субботу|каждое воскресенье|по понедельникам|по вторникам|по средам|по четвергам|по пятницам|по субботам|по воскресеньям|завтра|сегодня) в (\\d{1,2})(?::(\\d{2}))?[ ,:]+(.+)$");
    private static final Pattern UPLOAD = Pattern.compile("(?iu)^при загрузке документа[: ]+(.+)$");
    private static final List<String> WEEK = List.of("по понедельникам", "по вторникам", "по средам",
            "по четвергам", "по пятницам", "по субботам", "по воскресеньям");
    private static final List<String> EVERY = List.of("каждый понедельник", "каждый вторник", "каждую среду",
            "каждый четверг", "каждую пятницу", "каждую субботу", "каждое воскресенье");
    private final PersonalData data;
    private final Library files;
    private final Automations jobs;

    public WorkspaceChat(PersonalData data, Library files, Automations jobs) {
        this.data = data;
        this.files = files;
        this.jobs = jobs;
    }

    public String command(String owner, String raw) {
        String text = raw.strip();
        String lower = text.toLowerCase(Locale.ROOT);
        switch (lower) {
            case "моя память", "что ты обо мне знаешь?", "что ты помнишь?", "покажи память" -> {
                return lines(data.facts(owner).stream().map(f -> "#" + f.id() + "  " + f.text()).toList(),
                        "Память пуста. Напишите «Запомни: я живу в Казани».");
            }
            case "мои документы", "покажи документы" -> {
                return lines(files.files(owner).stream().map(f -> "#" + f.id() + "  " + f.name()).toList(),
                        "Прикрепите файл, чтобы искать по документам.");
            }
            case "мои задачи", "автоматизации", "покажи задачи" -> {
                return lines(jobs.jobs(owner).stream().map(WorkspaceChat::describe).toList(),
                        "Задач нет. Попробуйте «Напомни через 10 минут сделать перерыв».");
            }
            case "результаты задач" -> {
                return lines(jobs.runs(owner).stream().limit(10).map(r -> "#" + r.jobId() + "  " + r.task()
                        + "\n" + (r.result() == null ? "В работе" : r.result())).toList(), "Запусков пока нет.");
            }
            case "личный раздел" -> {
                return """
                        Моя память · Запомни: я живу в Казани · Измени запись 1: я живу в Москве · Забудь 1
                        Мои документы · Найди в документах: сроки · Перескажи документ 1 · По документу 1: какой срок? · Удали документ 1
                        Мои задачи · Напомни через 5 минут сделать перерыв · Каждый день в 9:00 напомни о встрече
                        По пятницам в 17:00 подготовь план выходных · При загрузке документа выдели ключевые сроки
                        Приостанови задачу 1 · Возобнови задачу 1 · Запусти задачу 1 · Удали задачу 1 · Результаты задач
                        """;
            }
        }
        var save = SAVE.matcher(text);
        if (save.matches()) return "Сохранено в памяти под №" + data.save(owner, null, save.group(1)).id();
        var edit = EDIT.matcher(text);
        if (edit.matches()) {
            data.save(owner, Long.parseLong(edit.group(1)), edit.group(2));
            return "Запись обновлена.";
        }
        var change = CHANGE.matcher(text);
        if (change.matches()) {
            long id = Long.parseLong(change.group(2));
            switch (change.group(1).toLowerCase(Locale.ROOT)) {
                case "забудь" -> data.forget(owner, id);
                case "удали документ" -> files.delete(owner, id);
                case "удали задачу" -> jobs.delete(owner, id);
                case "приостанови задачу" -> jobs.enable(owner, id, false);
                case "возобнови задачу" -> jobs.enable(owner, id, true);
                case "запусти задачу" -> jobs.runNow(owner, id);
            }
            return "Готово.";
        }
        var ask = ASK.matcher(text);
        if (ask.matches()) return files.ask(owner, Long.parseLong(ask.group(1)), ask.group(2), false).formatted();
        var summary = SUMMARY.matcher(text);
        if (summary.matches()) return files.ask(owner, Long.parseLong(summary.group(1)), null, true).formatted();
        var search = SEARCH.matcher(text);
        if (search.matches()) return files.ask(owner, null, search.group(1), false).formatted();

        String zone = ZoneId.systemDefault().getId();
        var later = LATER.matcher(text);
        if (later.matches()) {
            int amount = Integer.parseInt(later.group(1));
            long minutes = amount * (later.group(2).toLowerCase(Locale.ROOT).startsWith("час") ? 60L : 1L);
            return created(owner, new Automations.Request("REMINDER", later.group(3), "ONCE", null, zone,
                    Instant.now().plus(Duration.ofMinutes(minutes)).toEpochMilli()));
        }
        var upload = UPLOAD.matcher(text);
        if (upload.matches()) {
            return created(owner, new Automations.Request("SUMMARY", upload.group(1), "UPLOAD", null, zone, null));
        }
        var repeat = REPEAT.matcher(text);
        if (repeat.matches()) {
            String cadence = repeat.group(1).toLowerCase(Locale.ROOT);
            int hour = Integer.parseInt(repeat.group(2));
            int minute = repeat.group(3) == null ? 0 : Integer.parseInt(repeat.group(3));
            if (hour > 23 || minute > 59) throw new IllegalArgumentException("Проверьте время");
            String body = repeat.group(4);
            boolean remind = lower.startsWith("напоминай") || lower.startsWith("напомни")
                    || body.matches("(?iu)^напомни(?:ть)?(?:[ ,:].*)?$");
            boolean searchDocs = body.matches("(?iu)^найди в документах[: ].*");
            String action = remind ? "REMINDER" : searchDocs ? "SEARCH" : "PROMPT";
            if (remind) body = body.replaceFirst("(?iu)^напомни(?:ть)?(?: мне)?[ ,:]+", "");
            else if (searchDocs) body = body.replaceFirst("(?iu)^найди в документах[: ]+", "");
            if (cadence.equals("сегодня") || cadence.equals("завтра")) {
                long time = LocalDate.now().plusDays(cadence.equals("завтра") ? 1 : 0)
                        .atTime(hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
                return created(owner, new Automations.Request(action, body, "ONCE", null, zone, time));
            }
            if (EVERY.contains(cadence)) cadence = WEEK.get(EVERY.indexOf(cadence));
            String day = WEEK.contains(cadence) ? String.valueOf(WEEK.indexOf(cadence) + 1)
                    : cadence.equals("по будням") ? "MON-FRI" : "*";
            return created(owner, new Automations.Request(action, body, "CRON",
                    "0 " + minute + " " + hour + " * * " + day, zone, null));
        }
        if (lower.matches("(?s)^(запомни|по документу|измени запись|при загрузке документа|напомни|напоминай|перескажи документ)(?:[ ,:].*)?$")) {
            return "Проверьте формулировку. Напишите «Личный раздел», чтобы увидеть примеры.";
        }
        return null;
    }

    private String created(String owner, Automations.Request req) {
        return "Задание создано. " + describe(jobs.create(owner, req))
                + "\nРезультат появится в чате, когда агент запущен.";
    }

    private static String describe(Automations.Job job) {
        String next = !job.enabled() ? "неактивно" : job.next() == null ? "при загрузке файла"
                : Instant.ofEpochMilli(job.next()).atZone(ZoneId.of(job.zone())).toString();
        return "#" + job.id() + "  " + job.text() + " · " + next;
    }

    private static String lines(List<String> rows, String empty) {
        return rows.isEmpty() ? empty : String.join("\n", rows);
    }
}

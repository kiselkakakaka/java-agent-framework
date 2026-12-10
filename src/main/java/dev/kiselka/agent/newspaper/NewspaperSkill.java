package dev.kiselka.agent.newspaper;

import dev.kiselka.agent.skill.Skill;
import dev.kiselka.agent.skill.SkillContext;
import dev.kiselka.agent.skill.SkillParameter;
import dev.kiselka.agent.skill.SkillResult;
import org.springframework.stereotype.Component;

import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Навык «Утренняя газета»: пользователь в чате говорит, что хочет видеть
 * в газете (погода, новости, курсы валют и другие рубрики-сборщики), агент
 * ведёт подписку в БД; данные собираются по расписанию, утром LLM пишет выпуск,
 * и страница печатается на принтере, подключённом к ПК.
 * <p>
 * Действия: configure — настроить подписку, print — собрать и напечатать
 * выпуск сейчас, show — показать последний выпуск, status — что настроено.
 */
@Component
public class NewspaperSkill implements Skill {

    private static final DateTimeFormatter RU_DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private final NewspaperService service;
    private final SectionStore store;

    public NewspaperSkill(NewspaperService service, SectionStore store) {
        this.service = service;
        this.store = store;
    }

    @Override
    public String name() {
        return "newspaper";
    }

    @Override
    public String description() {
        return "Утренняя газета: настроить подписку на рубрики (погода, новости, курсы валют "
                + "и другие сборщики), собрать и напечатать выпуск прямо сейчас, показать последний "
                + "выпуск или статус. Данные рубрик собираются в БД по расписанию, утром выпуск "
                + "пишет LLM и печатается на принтере ПК";
    }

    @Override
    public List<SkillParameter> parameters() {
        return List.of(
                SkillParameter.required("action", "string",
                        "Что сделать: configure — настроить рубрики подписки, print — собрать "
                                + "и напечатать выпуск сейчас, show — показать последний выпуск, "
                                + "status — что настроено и когда собирались данные",
                        "configure"),
                SkillParameter.optional("sections", "string",
                        "Рубрики подписки свободным текстом, например: погода по Москве, "
                                + "новости, курсы валют",
                        "погода по Москве, новости, курсы валют"),
                SkillParameter.optional("city", "string",
                        "Город пользователя: для погоды и локальных данных выпуска", "Москва"),
                SkillParameter.optional("likes", "string",
                        "Что пользователь любит читать: темы, на которых ведущий делает акценты",
                        "технологии и космос"),
                SkillParameter.optional("dislikes", "string",
                        "Что пользователь не любит: эти темы не попадают в выпуск",
                        "спорт и шоу-бизнес"));
    }

    @Override
    public SkillResult execute(SkillContext context) {
        String action = normalizeAction(context.arg("action"));
        return switch (action) {
            case "configure" -> configure(context);
            case "print" -> printNow();
            case "show" -> show();
            case "status" -> status();
            default -> SkillResult.plain("Не понял действие «" + context.arg("action") + "». "
                    + "Доступно: configure (настроить рубрики), print (напечатать выпуск сейчас), "
                    + "show (показать последний выпуск), status (что настроено).");
        };
    }

    private SkillResult configure(SkillContext context) {
        String sections = context.arg("sections");
        String city = context.arg("city").isBlank()
                ? NewspaperService.extractCity(sections)
                : context.arg("city");
        NewspaperService.ConfigureResult result = service.configure(
                sections, city, context.arg("likes"), context.arg("dislikes"));
        if (result.profileQuestion() != null) {
            // первый запуск: собираем город и вкусы для персонального выпуска
            return SkillResult.of(result.profileQuestion(), Map.of("needs_profile", true));
        }
        if (result.enabled().isEmpty()) {
            return SkillResult.plain("Не распознал ни одной рубрики из «" + sections + "». "
                    + "Доступные рубрики:\n" + result.message()
                    + "\nНазови рубрику из списка — например «включи в газету погоду и новости».");
        }
        StringBuilder text = new StringBuilder("Газета обновлена ✅\nВ подписке теперь:\n");
        for (SectionConfig config : result.enabled()) {
            text.append("- ").append(config.title());
            if (!config.params().isEmpty()) {
                text.append(" (").append(params(config.params())).append(')');
            }
            text.append('\n');
        }
        text.append("\nДанные собираются в БД по расписанию, утренний выпуск печатается на принтере.\n")
                .append("Доступные рубрики сборщиков:\n").append(result.message());
        return SkillResult.of(text.toString(),
                Map.of("sections", result.enabled().stream().map(SectionConfig::id).toList()));
    }

    private SkillResult printNow() {
        try {
            NewspaperService.PublishResult result = service.publishNow(true);
            String preview = result.text().length() > 500
                    ? result.text().substring(0, 500) + "…"
                    : result.text();
            String printLine = result.printed()
                    ? "🖨️ " + result.printStatus()
                    : "⚠️ Выпуск собран, но не напечатан: " + result.printStatus();
            String text = "Выпуск на " + result.date() + " готов.\n" + printLine
                    + "\n\n- - -\n" + preview + "\n- - -\n\nHTML-версия: GET /api/newspaper/today";
            return SkillResult.of(text, Map.of(
                    "issue_date", result.date().toString(),
                    "printed", result.printed(),
                    "generated_by_llm", result.generatedByLlm()));
        } catch (IllegalStateException e) {
            return SkillResult.plain(e.getMessage());
        }
    }

    private SkillResult show() {
        Optional<IssueRecord> issue = store.latestIssue();
        if (issue.isEmpty()) {
            return SkillResult.plain("Выпусков пока нет — скажи «напечатай газету сейчас» "
                    + "или дождись утреннего выпуска по расписанию.");
        }
        IssueRecord record = issue.get();
        String status = record.printed() ? "выпуск напечатан ✅" : "выпуск на печать не уходил";
        return SkillResult.plain("Выпуск за " + record.issueDate() + " (" + status + "):\n\n"
                + record.content()
                + "\n\nHTML-версия: GET /api/newspaper/today");
    }

    private SkillResult status() {
        NewspaperService.StatusResult status = service.status();
        StringBuilder text = new StringBuilder("Подписка на газету:\n");
        for (NewspaperService.SectionStatus section : status.sections()) {
            text.append("- ").append(section.title()).append(" (").append(section.id()).append("): ")
                    .append(section.enabled() ? "включена" : "выключена");
            if (!section.collectorPresent()) {
                text.append(", ⚠️ сборщик отсутствует");
            }
            if (!section.params().isEmpty()) {
                text.append(", ").append(params(section.params()));
            }
            text.append(", данные: ").append(section.lastCollected()
                    .map(at -> java.time.LocalDateTime.ofInstant(at, java.time.ZoneId.systemDefault())
                            .format(DateTimeFormatter.ofPattern("dd.MM HH:mm")))
                    .orElse("ещё не собирались")).append('\n');
        }
        text.append('\n');
        if (status.latestIssue().isPresent()) {
            IssueRecord issue = status.latestIssue().get();
            text.append("Последний выпуск: ").append(issue.issueDate().format(RU_DATE))
                    .append(issue.printed() ? ", напечатан ✅" : ", не печатался");
        } else {
            text.append("Последний выпуск: ещё не собирался");
        }
        return SkillResult.plain(text.toString());
    }

    /** Синонимы действий: локальные LLM не всегда возвращают ровно configure/print/show/status. */
    private String normalizeAction(String raw) {
        String lower = raw.toLowerCase(Locale.ROOT).strip();
        if (lower.matches("(configure|print|show|status)")) {
            return lower;
        }
        if (containsAny(lower, "настрой", "подписк", "хочу", "добавь", "включ")) {
            return "configure";
        }
        if (containsAny(lower, "печат", "напечат", "выпусти", "собери")) {
            return "print";
        }
        if (containsAny(lower, "покаж", "прочит", "ознаком", "как выглядел")) {
            return "show";
        }
        if (containsAny(lower, "статус", "настроено", "когда собира")) {
            return "status";
        }
        return raw;
    }

    private boolean containsAny(String text, String... needles) {
        return java.util.Arrays.stream(needles).anyMatch(text::contains);
    }

    private String params(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        params.forEach((k, v) -> sb.append(sb.isEmpty() ? "" : ", ").append(k).append('=').append(v));
        return sb.toString();
    }
}

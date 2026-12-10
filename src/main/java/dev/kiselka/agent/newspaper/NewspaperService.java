package dev.kiselka.agent.newspaper;

import dev.kiselka.agent.profile.UserProfile;
import dev.kiselka.agent.profile.UserProfileService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Фасад газеты: сбор данных рубрик в БД, выпуск (композиция + печать),
 * настройка подписки из чата, статус. Планировщик, навык и REST API
 * работают только через этот класс.
 */
@Component
public class NewspaperService {

    private static final Logger log = LoggerFactory.getLogger(NewspaperService.class);

    /** Ключевые слова, по которым текст из чата превращается в рубрику подписки. */
    private static final Map<String, List<String>> KEYWORDS = Map.of(
            "weather", List.of("погод", "weather", "температур", "осадк", "дожд", "снег", "облач"),
            "news", List.of("новост", "news", "лента", "сми", "заголов", "пресс"),
            "currency", List.of("валют", "курс", "currency", "доллар", "евро", "юан"));

    /** Вопрос при первом запуске газеты: город и вкусы — для персонального выпуска. */
    public static final String PROFILE_QUESTION =
            "Чтобы газета была твоей, а не средней по больнице, скажи одним сообщением: "
                    + "в каком городе живёшь, что любишь читать, что не любишь. Например: "
                    + "«Я в Казани, люблю технологии и космос, не люблю спорт». Вкусы необязательны — "
                    + "можно просто: «настрой газету, я в Казани».";

    private final SectionStore store;
    private final CollectorRegistry collectors;
    private final NewspaperComposer composer;
    private final PrinterService printer;
    private final UserProfileService profiles;
    private final NewspaperProperties props;

    public NewspaperService(SectionStore store, CollectorRegistry collectors,
                            NewspaperComposer composer, PrinterService printer,
                            UserProfileService profiles, NewspaperProperties props) {
        this.store = store;
        this.collectors = collectors;
        this.composer = composer;
        this.printer = printer;
        this.profiles = profiles;
        this.props = props;
    }

    // ---------- сбор ----------

    /** Собрать все включённые рубрики сейчас и записать снимки в БД. */
    public Map<String, SectionSnapshot> collectAll() {
        Map<String, SectionSnapshot> fresh = new LinkedHashMap<>();
        for (SectionConfig section : store.enabledSections()) {
            fresh.put(section.id(), collectOne(withProfileCity(section)));
        }
        log.info("Сбор данных завершён: {} рубрик, ок: {}", fresh.size(),
                fresh.values().stream().filter(SectionSnapshot::ok).count());
        return fresh;
    }

    /** Собрать одну рубрику; сбой сборщика превращается в снимок со статусом error. */
    public SectionSnapshot collectOne(SectionConfig section) {
        Optional<SectionCollector> collector = collectors.byId(section.id());
        if (collector.isEmpty()) {
            return SectionSnapshot.error(section.id(), section.title(),
                    "в реестре нет сборщика для рубрики '" + section.id() + "'", Instant.now());
        }
        try {
            SectionSnapshot snapshot = collector.get().collect(section.params());
            store.saveSnapshot(section.id(), true, snapshot.body());
            log.info("Рубрика '{}' собрана", section.id());
            return snapshot;
        } catch (Exception e) {
            log.warn("Сборщик '{}' упал: {}", section.id(), e.getMessage());
            store.saveSnapshot(section.id(), false, e.getMessage());
            return SectionSnapshot.error(section.id(), section.title(), e.getMessage(), Instant.now());
        }
    }

    // ---------- выпуск ----------

    public record PublishResult(
            LocalDate date,
            List<String> sections,
            String text,
            boolean generatedByLlm,
            boolean printed,
            String printStatus
    ) {
    }

    /**
     * Выпуск «здесь и сейчас»: свежие снимки из БД (если данных нет — сбор
     * на месте), композиция через LLM, запись выпуска, опционально печать.
     */
    public PublishResult publishNow(boolean print) {
        LocalDate today = LocalDate.now();
        List<SectionConfig> sections = store.enabledSections().stream()
                .map(this::withProfileCity)
                .toList();
        if (sections.isEmpty()) {
            throw new IllegalStateException("В подписке нет рубрик — настрой газету: скажи агенту, "
                    + "что хочешь видеть в утренней газете (погода, новости, курсы валют).");
        }
        List<SectionSnapshot> snapshots = new ArrayList<>();
        for (SectionConfig section : sections) {
            Optional<SectionSnapshot> latest = store.latestSnapshot(section.id());
            if (latest.isPresent() && latest.get().ok()) {
                snapshots.add(new SectionSnapshot(section.id(), section.title(), true,
                        latest.get().body(), latest.get().collectedAt()));
            } else {
                snapshots.add(collectOne(section));
            }
        }
        NewspaperComposer.ComposeResult composed = composer.compose(today, snapshots, profiles.get());
        List<String> sectionIds = sections.stream().map(SectionConfig::id).toList();
        store.saveIssue(today, String.join(", ", sectionIds), composed.text(), composed.html());

        boolean printed = false;
        String printStatus = null;
        if (print) {
            String printable = TextLayout.document("Утренняя газета", TextLayout.formatDate(today),
                    composed.text(), TextLayout.DEFAULT_WIDTH);
            PrinterService.PrintOutcome outcome = printer.print("Утренняя газета", printable);
            printed = outcome.success();
            printStatus = outcome.message();
            if (printed) {
                store.issueByDate(today).ifPresent(issue -> store.markPrinted(issue.id(), outcome.message()));
            }
            log.info("Выпуск на {}: печать — {}", today, printStatus);
        }
        return new PublishResult(today, sectionIds, composed.text(), composed.generatedByLlm(),
                printed, printStatus);
    }

    /** Утренний выпуск по расписанию: собрать свежие данные и напечатать. */
    public PublishResult morningIssue() {
        collectAll();
        return publishNow(true);
    }

    // ---------- настройка подписки ----------

    public record ConfigureResult(List<SectionConfig> enabled, String message, String profileQuestion) {

        /** Совместимость: результат без вопроса о профиле. */
        public ConfigureResult(List<SectionConfig> enabled, String message) {
            this(enabled, message, null);
        }
    }

    /**
     * Настройка подписки свободным текстом: «погода по Москве, новости, курсы валют».
     * Рубрики сопоставляются сборщикам по ключевым словам; для погоды — город.
     * При первом запуске (профиль в БД пуст, данных не передано) газета не
     * настраивается молча, а спрашивает город и вкусы — ответ сохраняется в
     * user_profile и дальше персонализирует каждый выпуск.
     */
    public ConfigureResult configure(String sectionsText, String city) {
        return configure(sectionsText, city, null, null);
    }

    public ConfigureResult configure(String sectionsText, String city, String likes, String dislikes) {
        Optional<UserProfile> existing = profiles.get();
        boolean noUserData = (city == null || city.isBlank())
                && (likes == null || likes.isBlank())
                && (dislikes == null || dislikes.isBlank());
        if (noUserData && existing.isEmpty()) {
            // строка профиля ещё не создана: вопрос задаётся единожды — markAsked
            // её создаёт, и следующий configure уже не отвлекает пользователя
            profiles.markAsked();
            log.info("Первый запуск газеты: спрашиваю город и вкусы для персонального выпуска");
            return new ConfigureResult(List.of(), describeAvailable(), PROFILE_QUESTION);
        }
        profiles.save(city, likes, dislikes);

        String lower = sectionsText == null ? "" : sectionsText.toLowerCase(Locale.ROOT);
        List<SectionConfig> enabled = new ArrayList<>();
        for (SectionCollector collector : collectors.all()) {
            if (!matchesKeywords(lower, collector.sectionId())) {
                continue;
            }
            Map<String, String> params = new LinkedHashMap<>();
            store.section(collector.sectionId()).ifPresent(existingSection -> params.putAll(existingSection.params()));
            if ("weather".equals(collector.sectionId()) && city != null && !city.isBlank()) {
                params.put("city", city.strip());
            }
            store.upsertSection(collector.sectionId(), collector.title(), true, params);
            enabled.add(new SectionConfig(collector.sectionId(), collector.title(), true, params));
        }
        if (enabled.isEmpty()) {
            log.info("Настройка газеты: не распознано ни одной рубрики в «{}»", sectionsText);
        }
        return new ConfigureResult(enabled, describeAvailable(), null);
    }

    /** Город из профиля подставляется погоде, если у рубрики город не задан явно. */
    private SectionConfig withProfileCity(SectionConfig section) {
        if (!"weather".equals(section.id()) || section.params().containsKey("city")) {
            return section;
        }
        Map<String, String> params = new LinkedHashMap<>(section.params());
        profiles.get()
                .map(UserProfile::city)
                .filter(c -> c != null && !c.isBlank())
                .ifPresent(c -> params.put("city", c));
        return new SectionConfig(section.id(), section.title(), section.enabled(), params);
    }

    /** Города/штаты: «погода по москве» → запасной парсер города, если LLM не дал параметр city. */
    public static String extractCity(String sectionsText) {
        if (sectionsText == null) {
            return "";
        }
        var matcher = java.util.regex.Pattern
                .compile("(?:по|в|для)\\s+([а-яёa-z][а-яёa-z-]{2,})")
                .matcher(sectionsText.toLowerCase(Locale.ROOT));
        if (matcher.find()) {
            String raw = matcher.group(1);
            return Character.toUpperCase(raw.charAt(0)) + raw.substring(1);
        }
        return "";
    }

    private boolean matchesKeywords(String lowerText, String sectionId) {
        if (sectionId == null) {
            // сборщик-заглушка без идентификатора (мок в тестах) — пропускаем
            return false;
        }
        List<String> words = KEYWORDS.get(sectionId);
        if (words == null) {
            // сборщик без ключевых слов: включается только через REST API
            return false;
        }
        return words.stream().anyMatch(lowerText::contains);
    }

    public String describeAvailable() {
        return collectors.describe();
    }

    // ---------- статус ----------

    public record SectionStatus(String id, String title, boolean enabled, boolean collectorPresent,
                                Map<String, String> params, Optional<Instant> lastCollected) {
    }

    public record StatusResult(List<SectionStatus> sections, Optional<IssueRecord> latestIssue) {
    }

    public StatusResult status() {
        List<SectionStatus> list = new ArrayList<>();
        for (SectionConfig config : store.allSections()) {
            list.add(new SectionStatus(config.id(), config.title(), config.enabled(),
                    collectors.byId(config.id()).isPresent(), config.params(),
                    store.lastCollected(config.id())));
        }
        return new StatusResult(list, store.latestIssue());
    }

    // ---------- старт ----------

    /** При старте: дефолтные рубрики из реестра сборщиков и опциональный первый сбор. */
    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (!props.enabled()) {
            return;
        }
        if (store.sectionCount() == 0) {
            for (SectionCollector collector : collectors.all()) {
                store.ensureSection(collector.sectionId(), collector.title());
            }
            log.info("Подписка на газету пуста — включил дефолтные рубрики из реестра сборщиков");
        }
        if (props.collectOnStartup()) {
            log.info("collect-on-startup: собираю данные всех включённых рубрик");
            collectAll();
        }
    }
}

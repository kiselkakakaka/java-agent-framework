package dev.kiselka.agent.newspaper;

import dev.kiselka.agent.llm.LlmClient;
import dev.kiselka.agent.llm.LlmException;
import dev.kiselka.agent.newspaper.collector.CurrencyCollector;
import dev.kiselka.agent.newspaper.collector.NewsCollector;
import dev.kiselka.agent.newspaper.collector.WeatherCollector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * Интеграционные тесты газеты: H2 в режиме PostgreSQL прогоняет те же
 * XML-чейнджлоги Liquibase. Проверяем, что подписка, снимки рубрик и выпуски
 * реально живут в таблицах, а выпуск печатается (или честно отказывается
 * печататься в режиме off).
 */
@SpringBootTest
@ActiveProfiles("test")
class NewspaperPersistenceTest {

    @MockBean
    LlmClient llm;
    // реальные сборщики ходят в сеть — в тестах заменяем их заглушками,
    // чтобы в реестре остались только предсказуемые фикстуры
    @MockBean
    WeatherCollector weatherCollector;
    @MockBean
    NewsCollector newsCollector;
    @MockBean
    CurrencyCollector currencyCollector;

    @Autowired
    NewspaperService service;
    @Autowired
    SectionStore store;
    @Autowired
    JdbcTemplate jdbc;

    @TestConfiguration
    static class StubCollectors {

        @Bean
        SectionCollector weatherStub() {
            return new FixedCollector("weather", "Погода",
                    "Погода (Москва): сейчас +12°C, ясно. Днём: от +9 до +16°C.");
        }

        @Bean
        SectionCollector newsStub() {
            return new FixedCollector("news", "Новости", "Главное:\n- 08:15 Тестовая новость");
        }

        @Bean
        SectionCollector currencyStub() {
            return new FixedCollector("currency", "Курсы валют", "Курс ЦБ РФ:\nUSD — 92,30 ₽");
        }
    }

    /** Сборщик-фикстура: возвращает готовое тело снимка без сети. */
    static final class FixedCollector implements SectionCollector {

        private final String id;
        private final String title;
        private final String body;

        FixedCollector(String id, String title, String body) {
            this.id = id;
            this.title = title;
            this.body = body;
        }

        @Override
        public String sectionId() {
            return id;
        }

        @Override
        public String title() {
            return title;
        }

        @Override
        public String describe() {
            return "тестовый сборщик без сети";
        }

        @Override
        public SectionSnapshot collect(Map<String, String> params) {
            return ok(body);
        }
    }

    @BeforeEach
    void cleanTables() {
        jdbc.update("DELETE FROM newspaper_issue");
        jdbc.update("DELETE FROM newspaper_section_data");
        jdbc.update("DELETE FROM newspaper_section");
        jdbc.update("DELETE FROM user_profile");
    }

    private int count(String table) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return n == null ? 0 : n;
    }

    @Test
    void sectionUpsertIsIdempotentAndSwitchesState() {
        store.upsertSection("weather", "Погода", true, Map.of("city", "Москва"));
        store.upsertSection("weather", "Погода", true, Map.of("city", "Москва", "extra", "1"));

        assertThat(count("newspaper_section")).isEqualTo(1);
        SectionConfig config = store.section("weather").orElseThrow();
        assertThat(config.enabled()).isTrue();
        assertThat(config.params()).containsEntry("city", "Москва").containsEntry("extra", "1");

        store.upsertSection("weather", "Погода", false, Map.of());
        assertThat(store.section("weather").orElseThrow().enabled()).isFalse();
        assertThat(store.enabledSections()).isEmpty();
    }

    @Test
    void collectAllPersistsSnapshots() {
        store.upsertSection("weather", "Погода", true, Map.of());
        store.upsertSection("news", "Новости", true, Map.of());

        Map<String, SectionSnapshot> fresh = service.collectAll();

        assertThat(fresh).containsOnlyKeys("weather", "news");
        assertThat(fresh.values()).allMatch(SectionSnapshot::ok);
        Integer okSnapshots = jdbc.queryForObject(
                "SELECT COUNT(*) FROM newspaper_section_data WHERE status = 'ok'", Integer.class);
        assertThat(okSnapshots).isEqualTo(2);
        assertThat(store.latestSnapshot("weather")).isPresent();
        assertThat(store.latestSnapshot("weather").orElseThrow().body()).contains("+12°C");
        assertThat(store.lastCollected("weather")).isPresent();
    }

    @Test
    void publishNowStoresIssueAndRefusesToPrintWhenOff() {
        when(llm.complete(anyList(), any())).thenReturn("ДОБРОЕ УТРО! ВЫПУСК ГОТОВ.");
        store.upsertSection("weather", "Погода", true, Map.of());
        service.collectAll();

        NewspaperService.PublishResult result = service.publishNow(true);

        assertThat(result.generatedByLlm()).isTrue();
        assertThat(result.text()).contains("ДОБРОЕ УТРО! ВЫПУСК ГОТОВ.");
        assertThat(result.printed()).isFalse();
        assertThat(result.printStatus()).contains("отключена");

        assertThat(count("newspaper_issue")).isEqualTo(1);
        IssueRecord issue = store.issueByDate(result.date()).orElseThrow();
        assertThat(issue.content()).contains("ДОБРОЕ УТРО! ВЫПУСК ГОТОВ.");
        assertThat(issue.sections()).contains("weather");
        assertThat(issue.contentHtml()).contains("УТРЕННЯЯ ГАЗЕТА");
    }

    @Test
    void republishSameDayOverwritesSingleIssue() {
        when(llm.complete(anyList(), any())).thenReturn("ПЕРВЫЙ ВАРИАНТ");
        store.upsertSection("weather", "Погода", true, Map.of());
        service.publishNow(false);

        when(llm.complete(anyList(), any())).thenReturn("ВТОРОЙ ВАРИАНТ");
        service.publishNow(false);

        assertThat(count("newspaper_issue")).isEqualTo(1);
        assertThat(store.latestIssue().orElseThrow().content()).contains("ВТОРОЙ ВАРИАНТ");
    }

    @Test
    void issueStillBuiltWhenLlmIsDown() {
        when(llm.complete(anyList(), any())).thenThrow(new LlmException("LLM недоступна"));
        store.upsertSection("weather", "Погода", true, Map.of());

        NewspaperService.PublishResult result = service.publishNow(false);

        assertThat(result.generatedByLlm()).isFalse();
        assertThat(result.text()).contains("ПОГОДА").contains("черновая сборка");
        assertThat(store.latestIssue().orElseThrow().content()).contains("черновая сборка");
    }

    @Test
    void markPrintedFlagsTheIssue() {
        when(llm.complete(anyList(), any())).thenReturn("ВЫПУСК");
        store.upsertSection("weather", "Погода", true, Map.of());
        service.publishNow(false);

        IssueRecord issue = store.latestIssue().orElseThrow();
        store.markPrinted(issue.id(), "Напечатано через lp (CUPS)");

        IssueRecord after = store.issueByDate(issue.issueDate()).orElseThrow();
        assertThat(after.printed()).isTrue();
        assertThat(after.printStatus()).contains("lp");
        assertThat(after.createdAt()).isNotNull();
    }

    @Test
    void configurePersistsSubscription() {
        NewspaperService.ConfigureResult result = service.configure("погода по Москве и новости", "Москва");

        assertThat(result.enabled()).extracting(SectionConfig::id)
                .containsExactlyInAnyOrder("weather", "news");
        assertThat(store.enabledSections()).hasSize(2);
        assertThat(store.section("weather").orElseThrow().params())
                .containsEntry("city", "Москва");
    }

    @Test
    void firstConfigureWithoutDataAsksForProfileOnce() {
        NewspaperService.ConfigureResult first = service.configure("погода и новости", null);
        assertThat(first.profileQuestion()).isNotNull().contains("городе");

        NewspaperService.ConfigureResult second = service.configure("погода и новости", null);
        assertThat(second.profileQuestion()).as("второй раз навязчиво не спрашиваем").isNull();
    }

    @Test
    void profileAnswersPersistAndPersonalizeWeather() {
        when(llm.complete(anyList(), any())).thenReturn("ПЕРСОНАЛЬНЫЙ ВЫПУСК");

        // первый запуск: город и вкусы переданы — сохраняются в user_profile
        service.configure("погода и новости", "Казань", "технологии", "спорт");
        var profile = jdbc.queryForMap("SELECT city, likes, dislikes FROM user_profile WHERE id = 1");
        assertThat(profile.get("city")).isEqualTo("Казань");
        assertThat(profile.get("likes")).isEqualTo("технологии");
        assertThat(profile.get("dislikes")).isEqualTo("спорт");

        // погода без явного города берёт город из профиля
        store.upsertSection("weather", "Погода", true, Map.of());
        service.collectAll();

        // второй configure: вкусы не переданы — прежние не затираются
        service.configure("погода", null, null, null);
        var after = jdbc.queryForMap("SELECT likes FROM user_profile WHERE id = 1");
        assertThat(after.get("likes")).isEqualTo("технологии");
    }

    @Test
    void publishPassesReaderProfileToComposer() {
        when(llm.complete(anyList(), any())).thenReturn("ВЫПУСК");
        service.configure("погода", "Сочи", "море", null);
        store.upsertSection("weather", "Погода", true, Map.of());
        service.collectAll();

        service.publishNow(false);

        org.mockito.ArgumentCaptor<List<dev.kiselka.agent.llm.ChatMessage>> captor =
                org.mockito.ArgumentCaptor.forClass(List.class);
        org.mockito.Mockito.verify(llm).complete(captor.capture(), any());
        String system = captor.getValue().get(0).content();
        assertThat(system)
                .contains("живёт в Сочи")
                .contains("любит: море")
                .contains("Персонализация");
    }

    @Test
    void tablesExistWithExpectedColumns() {
        var columns = jdbc.queryForList(
                "SELECT COLUMN_NAME FROM information_schema.columns "
                        + "WHERE LOWER(table_name) = 'newspaper_issue'");
        List<String> names = StreamSupport.stream(columns.spliterator(), false)
                .map(row -> String.valueOf(row.get("COLUMN_NAME")).toLowerCase())
                .toList();

        assertThat(names).contains(
                "issue_date", "sections", "content", "content_html", "printed", "print_status",
                "printed_at");
    }
}

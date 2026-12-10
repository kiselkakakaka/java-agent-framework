package dev.kiselka.agent.newspaper;

import dev.kiselka.agent.skill.SkillContext;
import dev.kiselka.agent.skill.SkillResult;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Чат-навык газеты: настройка подписки свободным текстом, профиль читателя
 * при первом запуске, выпуск с печатью, показ последнего выпуска и статус.
 */
class NewspaperSkillTest {

    private final NewspaperService service = Mockito.mock(NewspaperService.class);
    private final SectionStore store = Mockito.mock(SectionStore.class);
    private final NewspaperSkill skill = new NewspaperSkill(service, store);

    private SkillContext ctx(Map<String, Object> args) {
        return new SkillContext("sess-1", "газета", args, List.of());
    }

    @Test
    void configureEnablesRecognizedSectionsWithCity() {
        when(service.configure(eq("погода по Москве, новости"), eq("Москва"), any(), any()))
                .thenReturn(new NewspaperService.ConfigureResult(
                        List.of(new SectionConfig("weather", "Погода", true, Map.of("city", "Москва")),
                                new SectionConfig("news", "Новости", true, Map.of())),
                        "- currency («Курсы валют»): курсы ЦБ РФ\n"));

        SkillResult result = skill.execute(ctx(Map.of(
                "action", "configure",
                "sections", "погода по Москве, новости",
                "city", "Москва")));

        assertThat(result.text())
                .contains("Газета обновлена")
                .contains("- Погода (city=Москва)")
                .contains("- Новости")
                .contains("- currency («Курсы валют»)");
        assertThat(result.meta().get("sections")).isEqualTo(List.of("weather", "news"));
    }

    @Test
    void firstRunAsksForCityAndTastesBeforeConfiguring() {
        when(service.configure(eq(""), eq(""), any(), any()))
                .thenReturn(new NewspaperService.ConfigureResult(
                        List.of(), "", NewspaperService.PROFILE_QUESTION));

        SkillResult result = skill.execute(ctx(Map.of("action", "configure")));

        assertThat(result.text())
                .contains("в каком городе живёшь")
                .contains("не любишь")
                .contains("Казани");
        assertThat(result.meta().get("needs_profile")).isEqualTo(true);
    }

    @Test
    void profileAnswersArePassedToConfigure() {
        when(service.configure(eq(""), eq("Казань"), eq("технологии"), eq("спорт")))
                .thenReturn(new NewspaperService.ConfigureResult(
                        List.of(new SectionConfig("weather", "Погода", true, Map.of("city", "Казань"))),
                        ""));

        skill.execute(ctx(Map.of(
                "action", "configure",
                "city", "Казань",
                "likes", "технологии",
                "dislikes", "спорт")));

        verify(service).configure("", "Казань", "технологии", "спорт");
    }

    @Test
    void cityFallbackParsedFromSectionsText() {
        when(service.configure(eq("погода по москве"), eq("Москве"), any(), any()))
                .thenReturn(new NewspaperService.ConfigureResult(
                        List.of(new SectionConfig("weather", "Погода", true, Map.of("city", "Москве"))),
                        ""));

        skill.execute(ctx(Map.of("action", "configure", "sections", "погода по москве")));

        verify(service).configure("погода по москве", "Москве", "", "");
    }

    @Test
    void unknownSectionsAreRejectedWithHints() {
        when(service.configure(eq("гороскопы"), eq(""), any(), any()))
                .thenReturn(new NewspaperService.ConfigureResult(List.of(), "- weather ..."));

        SkillResult result = skill.execute(ctx(Map.of("action", "configure", "sections", "гороскопы")));

        assertThat(result.text())
                .contains("Не распознал ни одной рубрики")
                .contains("Доступные рубрики");
    }

    @Test
    void printReturnsPreviewAndPrintStatus() {
        NewspaperService.PublishResult publish = new NewspaperService.PublishResult(
                LocalDate.of(2026, 11, 26), List.of("weather", "news"),
                "ДОБРОЕ УТРО! " + "Текст выпуска. ".repeat(60), true, true,
                "Отправлено на принтер «HP Deskjet» (Java Print Service)");
        when(service.publishNow(true)).thenReturn(publish);

        SkillResult result = skill.execute(ctx(Map.of("action", "print")));

        assertThat(result.text())
                .contains("Выпуск на 2026-11-26 готов")
                .contains("🖨️")
                .contains("Текст выпуска");
        assertThat(result.meta().get("printed")).isEqualTo(true);
        assertThat(result.meta().get("issue_date")).isEqualTo("2026-11-26");
    }

    @Test
    void printWithEmptySubscriptionExplainsWhatToDo() {
        when(service.publishNow(true))
                .thenThrow(new IllegalStateException("В подписке нет рубрик — настрой газету"));

        SkillResult result = skill.execute(ctx(Map.of("action", "print")));

        assertThat(result.text()).contains("В подписке нет рубрик");
    }

    @Test
    void showReturnsLatestIssue() {
        when(store.latestIssue()).thenReturn(Optional.of(new IssueRecord(
                1, LocalDate.of(2026, 11, 26), "weather, news",
                "ДОБРОЕ УТРО! Текст вчерашнего выпуска.", "<html/>", true, "Напечатано через lp", null)));

        SkillResult result = skill.execute(ctx(Map.of("action", "show")));

        assertThat(result.text())
                .contains("Выпуск за 2026-11-26")
                .contains("напечатан ✅")
                .contains("Текст вчерашнего выпуска");
    }

    @Test
    void showWithoutIssuesHintsNextStep() {
        when(store.latestIssue()).thenReturn(Optional.empty());

        SkillResult result = skill.execute(ctx(Map.of("action", "show")));

        assertThat(result.text()).contains("Выпусков пока нет");
    }

    @Test
    void statusListsSectionsAndLastIssue() {
        when(service.status()).thenReturn(new NewspaperService.StatusResult(
                List.of(new NewspaperService.SectionStatus("weather", "Погода", true, true,
                                Map.of("city", "Москва"), Optional.empty()),
                        new NewspaperService.SectionStatus("horoscope", "Гороскопы", false, true,
                                Map.of(), Optional.empty())),
                Optional.empty()));

        SkillResult result = skill.execute(ctx(Map.of("action", "status")));

        assertThat(result.text())
                .contains("- Погода (weather): включена, city=Москва, данные: ещё не собирались")
                .contains("- Гороскопы (horoscope): выключена")
                .contains("Последний выпуск: ещё не собирался");
    }

    @Test
    void unknownActionExplainsOptions() {
        SkillResult result = skill.execute(ctx(Map.of("action", "сделай красиво")));

        assertThat(result.text())
                .contains("Не понял действие")
                .contains("configure")
                .contains("print")
                .contains("show")
                .contains("status");
    }
}

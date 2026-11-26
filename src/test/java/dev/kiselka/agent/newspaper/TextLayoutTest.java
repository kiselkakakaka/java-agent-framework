package dev.kiselka.agent.newspaper;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Вёрстка газетной страницы: шапка, перенос строк, разделители —
 * всё печатается на любом принтере как plain text.
 */
class TextLayoutTest {

    private final SectionSnapshot weather = SectionSnapshot.ok(
            "weather", "Погода", "Погода (Москва): сейчас +12°C, ясно.", Instant.now());
    private final SectionSnapshot news = SectionSnapshot.ok(
            "news", "Новости", "Главное:\n- новость раз\n- новость два", Instant.now());

    @Test
    void pageHasHeaderSectionsAndDividers() {
        String page = TextLayout.page("Утренняя газета",
                TextLayout.formatDate(LocalDate.of(2026, 11, 26)), List.of(weather, news),
                TextLayout.DEFAULT_WIDTH);

        assertThat(page)
                .contains("УТРЕННЯЯ ГАЗЕТА")
                .contains("26 ноября 2026")
                .contains("ПОГОДА")
                .contains("НОВОСТИ")
                .contains("- - -")
                .contains("Погода (Москва): сейчас +12°C, ясно.");
    }

    @Test
    void wrapKeepsLinesWithinWidth() {
        String wrapped = TextLayout.wrap(
                "короткая строка\nэто очень длинная строка которую нужно аккуратно перенести по словам "
                        + "чтобы она уместилась в заданную ширину газетной колонки",
                40);

        assertThat(wrapped.split("\n")).allSatisfy(line ->
                assertThat(line.length()).isLessThanOrEqualTo(40));
        assertThat(wrapped).contains("короткая строка");
    }

    @Test
    void hardSplitsWordsLongerThanWidth() {
        String wrapped = TextLayout.wrap(
                "ссылка https://example.com/very/long/path/segment/that/never/ends", 20);

        assertThat(wrapped.split("\n")).allSatisfy(line ->
                assertThat(line.length()).isLessThanOrEqualTo(20));
    }

    @Test
    void documentAddsFooterAndWrappedBody() {
        String doc = TextLayout.document("Утренняя газета", TextLayout.formatDate(LocalDate.now()),
                "Первый абзац выпуска. " .repeat(20), 60);

        assertThat(doc)
                .startsWith("=".repeat(60))
                .contains("Выпущено агентом java-agent-framework");
        assertThat(doc.split("\n")).allSatisfy(line ->
                assertThat(line.length()).isLessThanOrEqualTo(60));
    }

    @Test
    void dateHeaderIsHumanReadable() {
        assertThat(TextLayout.formatDate(LocalDate.of(2026, 11, 26)))
                .contains("26 ноября 2026")
                .contains("четверг");
    }
}

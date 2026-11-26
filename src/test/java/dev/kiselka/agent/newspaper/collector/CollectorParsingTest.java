package dev.kiselka.agent.newspaper.collector;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Юнит-тесты сборщиков: разбор ответов внешних API на фикстурах, без сети.
 * Живые HTTP-вызовы — это тонкая обёртка вокруг этих методов.
 */
class CollectorParsingTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final WeatherCollector weather = new WeatherCollector(null, mapper);
    private final NewsCollector news = new NewsCollector(null);
    private final CurrencyCollector currency = new CurrencyCollector(null, mapper);

    // ---------- погода ----------

    @Test
    void weatherSummaryContainsCurrentAndDaily() throws Exception {
        String current = """
                {"temperature_2m":12.4,"apparent_temperature":10.1,"relative_humidity_2m":60,
                 "weather_code":2,"wind_speed_10m":3.4}
                """;
        String daily = """
                {"temperature_2m_max":[16.2],"temperature_2m_min":[9.8],
                 "precipitation_probability_max":[20]}
                """;
        String summary = weather.buildSummary("Москва", mapper.readTree(current), mapper.readTree(daily));

        assertThat(summary)
                .contains("Погода (Москва): сейчас 12,4°C")
                .contains("ощущается как 10,1°C")
                .contains("переменная облачность")
                .contains("ветер 3,4 м/с")
                .contains("влажность 60%")
                .contains("Днём: от 9,8°C до 16,2°C")
                .contains("Вероятность осадков 20%.");
    }

    @Test
    void weatherCodesTranslateToRussian() {
        assertThat(WeatherCollector.weatherDescription(0)).isEqualTo("ясно");
        assertThat(WeatherCollector.weatherDescription(61)).isEqualTo("небольшой дождь");
        assertThat(WeatherCollector.weatherDescription(95)).isEqualTo("гроза");
        assertThat(WeatherCollector.weatherDescription(999)).isEqualTo("неопределённая облачность");
    }

    // ---------- новости ----------

    @Test
    void rssKeepsFreshTitlesAndFiltersOld() throws Exception {
        String xml = rss(
                item("Свежая новость", rfc1123(OffsetDateTime.now().minusHours(1))),
                item("Вчерашняя-ночная", rfc1123(OffsetDateTime.now().minusHours(5))),
                item("Устаревшая новость", rfc1123(OffsetDateTime.now().minusHours(30))),
                item("Без даты", null));
        List<NewsCollector.NewsItem> items =
                news.parseTitles(xml, Instant.now().minus(Duration.ofHours(24)), 10);

        assertThat(items).extracting(NewsCollector.NewsItem::title)
                .containsExactly("Свежая новость", "Вчерашняя-ночная", "Без даты");
    }

    @Test
    void rssRespectsLimitAndSortsByDate() throws Exception {
        String xml = rss(
                item("Первая", rfc1123(OffsetDateTime.now().minusHours(6))),
                item("Вторая", rfc1123(OffsetDateTime.now().minusHours(2))),
                item("Третья", rfc1123(OffsetDateTime.now().minusHours(1))));
        List<NewsCollector.NewsItem> items =
                news.parseTitles(xml, Instant.now().minus(Duration.ofHours(24)), 2);

        assertThat(items).extracting(NewsCollector.NewsItem::title)
                .containsExactly("Третья", "Вторая");
    }

    @Test
    void rssWithoutFreshItemsReportsEmpty() throws Exception {
        String xml = rss(item("Давнишняя", rfc1123(OffsetDateTime.now().minusDays(10))));
        List<NewsCollector.NewsItem> items =
                news.parseTitles(xml, Instant.now().minus(Duration.ofHours(24)), 5);

        assertThat(items).isEmpty();
    }

    @Test
    void pubDateParsesRfc822IsoAndIgnoresGarbage() {
        assertThat(NewsCollector.parseDate("Mon, 23 Nov 2026 21:45:00 +0300")).isNotNull();
        assertThat(NewsCollector.parseDate("Mon, 23 Nov 2026 21:45:00 GMT")).isNotNull();
        assertThat(NewsCollector.parseDate("2026-11-23T21:45:00+03:00")).isNotNull();
        assertThat(NewsCollector.parseDate("не дата")).isNull();
        assertThat(NewsCollector.parseDate(null)).isNull();
    }

    private static String rfc1123(OffsetDateTime at) {
        return at.format(DateTimeFormatter.RFC_1123_DATE_TIME);
    }

    private static String item(String title, String pubDate) {
        return "<item><title>" + title + "</title>"
                + (pubDate == null ? "" : "<pubDate>" + pubDate + "</pubDate>")
                + "</item>";
    }

    private static String rss(String... items) {
        return "<rss version=\"2.0\"><channel><title>Lenta.ru</title>"
                + String.join("", items)
                + "</channel></rss>";
    }

    // ---------- валюты ----------

    @Test
    void currencyBodyShowsValueAndDailyDelta() throws Exception {
        String json = """
                {"Valute":{
                  "USD":{"Value":92.3,"Previous":91.8},
                  "EUR":{"Value":99.85,"Previous":100.05},
                  "CNY":{"Value":12.7}
                }}
                """;
        String body = currency.buildBody(mapper.readTree(json).path("Valute"),
                List.of("USD", "EUR", "CNY"));

        assertThat(body)
                .contains("USD — 92,30 ₽ (↑0,50 за сутки)")
                .contains("EUR — 99,85 ₽ (↓0,20 за сутки)")
                .contains("CNY — 12,70 ₽ (—0,00 за сутки)");
    }

    @Test
    void currencyMissingCodeIsReportedHonest() throws Exception {
        String json = "{\"Valute\":{\"USD\":{\"Value\":92.3,\"Previous\":91.8}}}";
        String body = currency.buildBody(mapper.readTree(json).path("Valute"), List.of("JPY"));

        assertThat(body).contains("JPY — нет данных в отчёте ЦБ");
    }

    @Test
    void currencyCodesParseFromFreeText() {
        assertThat(CurrencyCollector.parseCodes("usd, eur; cny JPY"))
                .containsExactly("USD", "EUR", "CNY", "JPY");
    }
}

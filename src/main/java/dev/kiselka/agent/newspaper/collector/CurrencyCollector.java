package dev.kiselka.agent.newspaper.collector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.kiselka.agent.newspaper.NewspaperProperties;
import dev.kiselka.agent.newspaper.SectionCollector;
import dev.kiselka.agent.newspaper.SectionSnapshot;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Рубрика «Курсы валют»: бесплатный JSON ЦБ РФ (cbr-xml-daily.ru, без ключа).
 * Показывает курс и динамику за день. Параметры рубрики: currencies —
 * коды через запятую (USD,EUR,CNY).
 */
@Component
public class CurrencyCollector implements SectionCollector {

    private static final String DAILY_URL = "https://www.cbr-xml-daily.ru/daily_json.js";

    private final NewspaperProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public CurrencyCollector(NewspaperProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
    }

    @Override
    public String sectionId() {
        return "currency";
    }

    @Override
    public String title() {
        return "Курсы валют";
    }

    @Override
    public String describe() {
        return "курсы ЦБ РФ к рублю за сутки (USD, EUR, CNY...), без API-ключа; параметр currencies";
    }

    @Override
    public SectionSnapshot collect(Map<String, String> params) throws Exception {
        String currencies = params.getOrDefault("currencies", props.currencies() == null ? "USD,EUR" : props.currencies());
        JsonNode root = getJson(DAILY_URL);
        return ok(buildBody(root.path("Valute"), parseCodes(currencies)));
    }

    /** Тело рубрики из JSON ЦБ — вынесено для юнит-тестов. */
    String buildBody(JsonNode valute, List<String> codes) {
        List<String> lines = new ArrayList<>();
        for (String code : codes) {
            JsonNode v = valute.path(code);
            if (v.isMissingNode() || !v.hasNonNull("Value")) {
                lines.add(code + " — нет данных в отчёте ЦБ");
                continue;
            }
            double value = v.path("Value").asDouble();
            double previous = v.path("Previous").asDouble(value);
            double delta = value - previous;
            String direction = delta > 0 ? "↑" : delta < 0 ? "↓" : "—";
            lines.add(String.format(Locale.forLanguageTag("ru"),
                    "%s — %.2f ₽ (%s%.2f за сутки)", code, value, direction, Math.abs(delta)));
        }
        return "Курс ЦБ РФ:\n" + String.join("\n", lines);
    }

    static List<String> parseCodes(String currencies) {
        return Arrays.stream(currencies.split("[,;\\s]+"))
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .map(String::toUpperCase)
                .toList();
    }

    private JsonNode getJson(String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("User-Agent", "java-agent-framework-newspaper")
                .GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("ЦБ РФ вернул HTTP " + response.statusCode());
        }
        return mapper.readTree(response.body());
    }
}

package dev.kiselka.agent.newspaper.collector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.kiselka.agent.newspaper.NewspaperProperties;
import dev.kiselka.agent.newspaper.SectionCollector;
import dev.kiselka.agent.newspaper.SectionSnapshot;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;

/**
 * Рубрика «Погода»: Open-Meteo (бесплатный API, без ключа).
 * Сначала геокодинг города (находим координаты), затем текущая погода
 * и прогноз на день. Параметры рубрики: city — город.
 */
@Component
public class WeatherCollector implements SectionCollector {

    private static final String GEO_URL = "https://geocoding-api.open-meteo.com/v1/search";
    private static final String FORECAST_URL = "https://api.open-meteo.com/v1/forecast";

    private final NewspaperProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public WeatherCollector(NewspaperProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
    }

    @Override
    public String sectionId() {
        return "weather";
    }

    @Override
    public String title() {
        return "Погода";
    }

    @Override
    public String describe() {
        return "погода по городу через Open-Meteo, без API-ключа; параметр city";
    }

    @Override
    public SectionSnapshot collect(Map<String, String> params) throws Exception {
        String city = params.getOrDefault("city", props.defaultCity() == null ? "Москва" : props.defaultCity());
        JsonNode place = getJson(GEO_URL + "?name=" + URLEncoder.encode(city, StandardCharsets.UTF_8)
                + "&count=1&language=ru&format=json").path("results");
        if (!place.isArray() || place.isEmpty()) {
            throw new IllegalStateException("город «" + city + "» не найден в геокодере");
        }
        JsonNode p = place.get(0);
        String resolvedName = p.path("name").asText(city);
        JsonNode forecast = getJson(FORECAST_URL
                + "?latitude=" + p.path("latitude").asText()
                + "&longitude=" + p.path("longitude").asText()
                + "&current=temperature_2m,apparent_temperature,relative_humidity_2m,precipitation,weather_code,wind_speed_10m"
                + "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max"
                + "&timezone=auto&forecast_days=1");
        return ok(buildSummary(resolvedName, forecast.path("current"), forecast.path("daily")));
    }

    /** Человекочитаемая сводка из ответа Open-Meteo — вынесена для юнит-тестов. */
    String buildSummary(String city, JsonNode current, JsonNode daily) {
        StringBuilder sb = new StringBuilder();
        // город в скобках — фраза не ломается ни при одном падеже («Москва», «в Москве»)
        sb.append("Погода (").append(city).append("): сейчас ")
                .append(temp(current.path("temperature_2m")))
                .append(", ощущается как ").append(temp(current.path("apparent_temperature")))
                .append(", ").append(weatherDescription(current.path("weather_code").asInt(-1)));
        if (!current.path("wind_speed_10m").isMissingNode()) {
            sb.append(", ветер ").append(fmt(current.path("wind_speed_10m").asDouble())).append(" м/с");
        }
        if (!current.path("relative_humidity_2m").isMissingNode()) {
            sb.append(", влажность ").append(current.path("relative_humidity_2m").asInt()).append("%");
        }
        sb.append('.');
        JsonNode min = daily.path("temperature_2m_min");
        JsonNode max = daily.path("temperature_2m_max");
        JsonNode prob = daily.path("precipitation_probability_max");
        if (max.isArray() && !max.isEmpty()) {
            sb.append(" Днём: от ").append(temp(min.get(0))).append(" до ").append(temp(max.get(0))).append('.');
            if (prob.isArray() && !prob.isEmpty()) {
                sb.append(" Вероятность осадков ").append(prob.get(0).asInt()).append("%.");
            }
        }
        return sb.toString();
    }

    /** Расшифровка WMO weather code на русский. */
    static String weatherDescription(int code) {
        return switch (code) {
            case 0 -> "ясно";
            case 1 -> "преимущественно ясно";
            case 2 -> "переменная облачность";
            case 3 -> "пасмурно";
            case 45, 48 -> "туман";
            case 51, 53, 55 -> "морось";
            case 56, 57 -> "ледяная морось";
            case 61 -> "небольшой дождь";
            case 63 -> "дождь";
            case 65 -> "сильный дождь";
            case 66, 67 -> "ледяной дождь";
            case 71 -> "небольшой снег";
            case 73 -> "снег";
            case 75 -> "сильный снег";
            case 77 -> "снежные зёрна";
            case 80, 81, 82 -> "ливни";
            case 85, 86 -> "снегопад";
            case 95 -> "гроза";
            case 96, 99 -> "гроза с градом";
            default -> "неопределённая облачность";
        };
    }

    private String temp(JsonNode node) {
        return node.isMissingNode() ? "нет данных" : fmt(node.asDouble()) + "°C";
    }

    private String fmt(double value) {
        if (value == Math.floor(value)) {
            return String.valueOf((long) value);
        }
        return String.format(Locale.forLanguageTag("ru"), "%.1f", value);
    }

    private JsonNode getJson(String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("User-Agent", "java-agent-framework-newspaper")
                .GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("Open-Meteo вернул HTTP " + response.statusCode());
        }
        return mapper.readTree(response.body());
    }
}

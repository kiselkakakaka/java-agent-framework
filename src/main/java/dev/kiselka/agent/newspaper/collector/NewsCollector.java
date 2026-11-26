package dev.kiselka.agent.newspaper.collector;

import dev.kiselka.agent.newspaper.NewspaperProperties;
import dev.kiselka.agent.newspaper.SectionCollector;
import dev.kiselka.agent.newspaper.SectionSnapshot;
import org.springframework.stereotype.Component;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilderFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Рубрика «Новости»: любая RSS-лента (по умолчанию — lenta.ru).
 * Берёт заголовки за последние 24 часа без внешних зависимостей —
 * RSS парсится стандартным XML-парсером JDK с выключенным DOCTYPE (защита от XXE).
 * Параметры рубрики: url — другая лента, max — сколько заголовков.
 */
@Component
public class NewsCollector implements SectionCollector {

    private final NewspaperProperties props;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public NewsCollector(NewspaperProperties props) {
        this.props = props;
    }

    @Override
    public String sectionId() {
        return "news";
    }

    @Override
    public String title() {
        return "Новости";
    }

    @Override
    public String describe() {
        return "заголовки из RSS-ленты за последние сутки; параметры url и max";
    }

    @Override
    public SectionSnapshot collect(Map<String, String> params) throws Exception {
        String url = params.getOrDefault("url", props.newsFeedUrl() == null ? "" : props.newsFeedUrl());
        int max = params.containsKey("max")
                ? Integer.parseInt(params.get("max"))
                : Math.max(1, props.newsItems());
        if (url.isBlank()) {
            throw new IllegalStateException("не задана RSS-лента (news-feed-url)");
        }
        String xml = httpGet(url);
        List<NewsItem> items = parseTitles(xml, Instant.now().minus(Duration.ofHours(24)), max);
        if (items.isEmpty()) {
            return ok("За последние сутки в ленте нет свежих материалов.");
        }
        StringBuilder sb = new StringBuilder("Главное за последние 24 часа:\n");
        DateTimeFormatter time = DateTimeFormatter.ofPattern("HH:mm");
        for (NewsItem item : items) {
            sb.append("- ");
            if (item.published() != null) {
                sb.append(item.published().atZone(ZoneId.systemDefault()).format(time)).append("  ");
            }
            sb.append(item.title()).append('\n');
        }
        return ok(sb.toString().stripTrailing());
    }

    /** Парсинг RSS в список заголовков — вынесен для юнит-тестов на фикстурах. */
    List<NewsItem> parseTitles(String xml, Instant after, int max) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
        dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        dbf.setXIncludeAware(false);
        dbf.setExpandEntityReferences(false);

        Element root = dbf.newDocumentBuilder()
                .parse(new org.xml.sax.InputSource(new java.io.StringReader(xml)))
                .getDocumentElement();
        List<NewsItem> items = new ArrayList<>();
        var nodes = root.getElementsByTagName("item");
        for (int i = 0; i < nodes.getLength() && items.size() < max * 3; i++) {
            Element item = (Element) nodes.item(i);
            String title = childText(item, "title");
            if (title == null || title.isBlank()) {
                continue;
            }
            items.add(new NewsItem(title.strip(), parseDate(childText(item, "pubDate"))));
        }
        // сначала самые свежие; записи без даты — в конец
        items.sort(Comparator.comparing(NewsItem::published,
                Comparator.nullsLast(Comparator.reverseOrder())));
        List<NewsItem> fresh = items.stream()
                .filter(n -> n.published() == null || !n.published().isBefore(after))
                .limit(max)
                .toList();
        // если датировок нет вовсе — отдаём просто первые max заголовков
        return fresh.isEmpty() && items.stream().allMatch(n -> n.published() == null)
                ? items.stream().limit(max).toList()
                : fresh;
    }

    /** RFC-822 и ISO-8601 даты RSS; нераспознанная дата → null (не роняем рубрику). */
    static Instant parseDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.strip();
        List<DateTimeFormatter> formats = List.of(
                DateTimeFormatter.RFC_1123_DATE_TIME,
                DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.ENGLISH),
                DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        for (DateTimeFormatter format : formats) {
            try {
                return OffsetDateTime.parse(value, format).toInstant();
            } catch (DateTimeParseException ignored) {
                // пробуем следующий формат
            }
        }
        return null;
    }

    private String childText(Element parent, String tag) {
        var nodes = parent.getElementsByTagName(tag);
        if (nodes.getLength() == 0) {
            return null;
        }
        return nodes.item(0).getTextContent();
    }

    private String httpGet(String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("User-Agent", "java-agent-framework-newspaper")
                .GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("лента вернула HTTP " + response.statusCode());
        }
        return response.body();
    }

    record NewsItem(String title, Instant published) {
    }
}

package dev.kiselka.agent.newspaper;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Реестр сборщиков рубрик: собирает все бины {@link SectionCollector} в карту
 * по идентификатору. Расширение газеты = новый бин-сборщик, ничего в конфиге
 * править не нужно.
 */
@Component
public class CollectorRegistry {

    private final Map<String, SectionCollector> collectors;

    public CollectorRegistry(List<SectionCollector> beans) {
        this.collectors = beans.stream()
                .collect(Collectors.toMap(
                        SectionCollector::sectionId,
                        c -> c,
                        (a, b) -> a,
                        LinkedHashMap::new));
    }

    public Optional<SectionCollector> byId(String sectionId) {
        return Optional.ofNullable(sectionId).map(collectors::get);
    }

    public List<SectionCollector> all() {
        return List.copyOf(collectors.values());
    }

    /** Список рубрик для ответов агенту: идентификатор, имя и источник данных. */
    public String describe() {
        StringBuilder sb = new StringBuilder();
        for (SectionCollector c : collectors.values()) {
            sb.append("- ").append(c.sectionId()).append(" («").append(c.title()).append("»): ")
                    .append(c.describe()).append('\n');
        }
        return sb.toString();
    }
}

package dev.kiselka.agent.newspaper;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * REST API газеты: подписка на рубрики, ручной сбор, выпуск с печатью
 * и последний выпуск (текст + HTML-версия для браузера).
 */
@RestController
@RequestMapping("/api/newspaper")
public class NewspaperController {

    private final NewspaperService service;
    private final SectionStore store;
    private final CollectorRegistry collectors;

    public NewspaperController(NewspaperService service, SectionStore store,
                               CollectorRegistry collectors) {
        this.service = service;
        this.store = store;
        this.collectors = collectors;
    }

    /** Текущая подписка и список доступных сборщиков-рубрик. */
    @GetMapping("/sections")
    public Map<String, Object> sections() {
        return Map.of(
                "sections", store.allSections().stream().map(NewspaperController::sectionView).toList(),
                "collectors", collectors.all().stream()
                        .map(c -> Map.<String, Object>of(
                                "id", c.sectionId(),
                                "title", c.title(),
                                "describe", c.describe()))
                        .toList());
    }

    /** Машинная настройка рубрики: включённость и параметры сборщика. */
    @PutMapping("/sections")
    public ResponseEntity<?> updateSection(@RequestBody SectionUpdate update) {
        if (update.name() == null || update.name().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Не указано имя рубрики (name)"));
        }
        String title = collectors.byId(update.name())
                .map(SectionCollector::title)
                .orElse(update.name());
        boolean enabled = update.enabled() == null || update.enabled();
        Map<String, String> params = update.params() == null ? Map.of() : update.params();
        store.upsertSection(update.name(), title, enabled, params);
        return ResponseEntity.ok(store.section(update.name())
                .map(NewspaperController::sectionView)
                .orElse(Map.of("name", update.name())));
    }

    /** Ручной сбор всех включённых рубрик — как дневной cron, но сразу. */
    @PostMapping("/collect")
    public Map<String, Object> collect() {
        Map<String, SectionSnapshot> fresh = service.collectAll();
        List<Map<String, Object>> items = fresh.entrySet().stream()
                .map(e -> Map.<String, Object>of(
                        "section", e.getKey(),
                        "ok", e.getValue().ok(),
                        "body", e.getValue().body()))
                .toList();
        return Map.of("collected", items);
    }

    /** Выпуск сейчас: свежие снимки → LLM → БД → принтер. */
    @PostMapping("/print")
    public ResponseEntity<?> printNow() {
        try {
            NewspaperService.PublishResult result = service.publishNow(true);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("date", result.date().toString());
            body.put("sections", result.sections());
            body.put("text", result.text());
            body.put("generated_by_llm", result.generatedByLlm());
            body.put("printed", result.printed());
            body.put("print_status", result.printStatus());
            return ResponseEntity.ok(body);
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    /** Последний выпуск: текст для чата и HTML-версия для браузера. */
    @GetMapping("/today")
    public Map<String, Object> today() {
        return store.latestIssue()
                .<Map<String, Object>>map(issue -> {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("date", issue.issueDate().toString());
                    body.put("sections", issue.sections());
                    body.put("content", issue.content());
                    body.put("content_html", issue.contentHtml());
                    body.put("printed", issue.printed());
                    body.put("print_status", issue.printStatus());
                    return body;
                })
                .orElseGet(() -> Map.of("message",
                        "Выпусков ещё нет — скажи агенту «напечатай газету сейчас» или дождись утра"));
    }

    private static Map<String, Object> sectionView(SectionConfig config) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", config.id());
        view.put("title", config.title());
        view.put("enabled", config.enabled());
        view.put("params", config.params());
        return view;
    }

    public record SectionUpdate(String name, Boolean enabled, Map<String, String> params) {
    }
}

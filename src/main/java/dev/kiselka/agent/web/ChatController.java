package dev.kiselka.agent.web;

import dev.kiselka.agent.agent.AgentAnswer;
import dev.kiselka.agent.agent.AgentOrchestrator;
import dev.kiselka.agent.skill.SkillRegistry;
import dev.kiselka.agent.trace.RoutingTraceRecorder;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * API чата: диалог, список навыков и трейс роутинга для веб-интерфейса.
 */
@RestController
@RequestMapping("/api")
public class ChatController {

    private final AgentOrchestrator orchestrator;
    private final SkillRegistry registry;
    private final RoutingTraceRecorder trace;

    public ChatController(AgentOrchestrator orchestrator, SkillRegistry registry,
                          RoutingTraceRecorder trace) {
        this.orchestrator = orchestrator;
        this.registry = registry;
        this.trace = trace;
    }

    @PostMapping("/chat")
    public AgentAnswer chat(@Valid @RequestBody ChatRequest request) {
        String sessionId = request.sessionId() == null || request.sessionId().isBlank()
                ? UUID.randomUUID().toString()
                : request.sessionId();
        return orchestrator.handle(sessionId, request.message());
    }

    @GetMapping("/skills")
    public List<Map<String, Object>> skills() {
        return registry.describeForApi();
    }

    /** Трейс роутинга сессии: видно, куда какое сообщение ушло. */
    @GetMapping("/trace")
    public Map<String, Object> trace(@RequestParam String sessionId,
                                     @RequestParam(defaultValue = "50") int limit) {
        return Map.of("sessionId", sessionId, "entries", trace.recent(sessionId, limit));
    }

    @GetMapping("/health")
    public ResponseEntity<Map<String, String>> health() {
        return ResponseEntity.ok(Map.of("status", "ok"));
    }
}

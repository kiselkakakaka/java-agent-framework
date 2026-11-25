package dev.kiselka.agent.web;

import dev.kiselka.agent.agent.AgentAnswer;
import dev.kiselka.agent.agent.AgentOrchestrator;
import dev.kiselka.agent.skill.SkillRegistry;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * API чата: диалог и список навыков для веб-интерфейса.
 */
@RestController
@RequestMapping("/api")
public class ChatController {

    private final AgentOrchestrator orchestrator;
    private final SkillRegistry registry;

    public ChatController(AgentOrchestrator orchestrator, SkillRegistry registry) {
        this.orchestrator = orchestrator;
        this.registry = registry;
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

    @GetMapping("/health")
    public ResponseEntity<Map<String, String>> health() {
        return ResponseEntity.ok(Map.of("status", "ok"));
    }
}

package dev.kiselka.agent.web;

import dev.kiselka.agent.agent.AgentAnswer;
import dev.kiselka.agent.agent.AgentOrchestrator;
import dev.kiselka.agent.skill.SkillRegistry;
import dev.kiselka.agent.trace.RoutingTraceRecorder;
import dev.kiselka.agent.workspace.PersonalData;
import dev.kiselka.agent.workspace.WorkspaceChat;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.RequestHeader;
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
    private final WorkspaceChat commands;
    private final PersonalData personal;

    public ChatController(AgentOrchestrator orchestrator, SkillRegistry registry,
                          RoutingTraceRecorder trace, WorkspaceChat commands, PersonalData personal) {
        this.commands = commands;
        this.personal = personal;
        this.orchestrator = orchestrator;
        this.registry = registry;
        this.trace = trace;
    }

    @PostMapping("/chat")
    public AgentAnswer chat(@Valid @RequestBody ChatRequest request,
                            @RequestHeader(value = PersonalData.HEADER, required = false) String key) {
        String sessionId = request.sessionId() == null || request.sessionId().isBlank()
                ? UUID.randomUUID().toString()
                : request.sessionId();
        String conversation = PersonalData.session(key, sessionId);
        if (key == null) return orchestrator.handle(conversation, request.message());
        String owner = PersonalData.owner(key);
        long start = System.currentTimeMillis();
        // Личные команды не дублируем в истории, логах или подсказках модели.
        String result = commands.command(owner, request.message());
        if (result != null) {
            return new AgentAnswer(result, new AgentAnswer.Meta("workspace", "code", null, Map.of(),
                    false, List.of(), false, List.of(), System.currentTimeMillis() - start, List.of()));
        }
        return orchestrator.handle(conversation, request.message(), () -> personal.context(owner, request.message()));
    }

    @GetMapping("/skills")
    public List<Map<String, Object>> skills() {
        return registry.describeForApi();
    }

    /** Трейс роутинга сессии: видно, куда какое сообщение ушло. */
    @GetMapping("/trace")
    public Map<String, Object> trace(@RequestParam String sessionId,
                                     @RequestParam(defaultValue = "50") int limit,
                                     @RequestHeader(value = PersonalData.HEADER, required = false) String key) {
        return Map.of("sessionId", sessionId, "entries", trace.recent(PersonalData.session(key, sessionId), Math.min(100, limit)));
    }

    @GetMapping("/health")
    public ResponseEntity<Map<String, String>> health() {
        return ResponseEntity.ok(Map.of("status", "ok"));
    }
}

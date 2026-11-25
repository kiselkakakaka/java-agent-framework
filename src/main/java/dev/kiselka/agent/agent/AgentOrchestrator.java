package dev.kiselka.agent.agent;

import dev.kiselka.agent.llm.ChatMessage;
import dev.kiselka.agent.llm.LlmClient;
import dev.kiselka.agent.llm.LlmException;
import dev.kiselka.agent.llm.LlmOptions;
import dev.kiselka.agent.memory.ConversationMemory;
import dev.kiselka.agent.parsing.ArgumentParser;
import dev.kiselka.agent.parsing.MissingArgumentsException;
import dev.kiselka.agent.router.RoutingDecision;
import dev.kiselka.agent.router.SkillRouter;
import dev.kiselka.agent.skill.Skill;
import dev.kiselka.agent.skill.SkillContext;
import dev.kiselka.agent.skill.SkillResult;
import dev.kiselka.agent.skill.prompt.PromptSkill;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Конвейер обработки одного сообщения:
 * <pre>
 * сообщение → роутер (LLM) → парсер аргументов (LLM) → навык (код или LLM) → ответ
 *                  └──── не подошло ────→ обычный ассистент (LLM)
 * </pre>
 * Каждый шаг логируется, сбои превращаются в понятный ответ пользователю,
 * а не в 500-ку. История диалога пишется в память до и после обработки.
 */
@Component
public class AgentOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(AgentOrchestrator.class);

    private final SkillRouter router;
    private final ArgumentParser parser;
    private final dev.kiselka.agent.skill.SkillRegistry registry;
    private final ConversationMemory memory;
    private final LlmClient llm;
    private final AssistantProperties assistantProps;

    public AgentOrchestrator(SkillRouter router, ArgumentParser parser,
                             dev.kiselka.agent.skill.SkillRegistry registry,
                             ConversationMemory memory, LlmClient llm,
                             AssistantProperties assistantProps) {
        this.router = router;
        this.parser = parser;
        this.registry = registry;
        this.memory = memory;
        this.llm = llm;
        this.assistantProps = assistantProps;
    }

    public AgentAnswer handle(String sessionId, String userMessage) {
        long start = System.currentTimeMillis();
        memory.append(sessionId, ChatMessage.user(userMessage));
        List<ChatMessage> history = memory.history(sessionId);

        String answer;
        AgentAnswer.Meta meta;
        try {
            RoutingDecision decision = router.route(userMessage, history);
            if (decision.isNone()) {
                answer = directAnswer(history);
                meta = meta("assistant", "assistant", decision.confidence(), Map.of(), false, start);
            } else {
                Skill skill = registry.byName(decision.skill()).orElseThrow();
                SkillOutcome outcome = runSkill(skill, userMessage, history, decision, start);
                answer = outcome.answer();
                meta = outcome.meta();
            }
        } catch (LlmException e) {
            log.warn("LLM недоступна: {}", e.getMessage());
            answer = "LLM сейчас недоступна: " + e.getMessage();
            meta = meta("error", "error", null, Map.of(), false, start);
        }

        memory.append(sessionId, ChatMessage.assistant(answer));
        return new AgentAnswer(answer, meta);
    }

    private SkillOutcome runSkill(Skill skill, String userMessage,
                                  List<ChatMessage> history, RoutingDecision decision, long start) {
        String skillType = skill instanceof PromptSkill ? "prompt" : "code";
        log.info("Запрос уходит навыку '{}' ({})", skill.name(), skillType);

        Map<String, Object> arguments;
        try {
            arguments = parser.parseArguments(skill, userMessage);
        } catch (MissingArgumentsException e) {
            log.info("Навык '{}': не хватает аргументов {}", skill.name(), e.missing());
            String answer = "Чтобы выполнить навык «" + skill.name() + "», не хватает данных: "
                    + String.join(", ", e.missing()) + ". Уточни, пожалуйста.";
            return new SkillOutcome(answer, meta(skill.name(), skillType, decision.confidence(), Map.of(), true, start));
        }

        SkillResult result = skill.execute(new SkillContext(userMessage, arguments, history));
        return new SkillOutcome(
                result.text(),
                meta(skill.name(), skillType, decision.confidence(), arguments, false, start));
    }

    private String directAnswer(List<ChatMessage> history) {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(ChatMessage.system(assistantProps.systemPrompt()));
        messages.addAll(history);
        return llm.complete(messages, LlmOptions.of(0.3));
    }

    private AgentAnswer.Meta meta(String skill, String type, Double confidence,
                                  Map<String, Object> arguments, boolean clarified, long start) {
        return new AgentAnswer.Meta(skill, type, confidence, arguments, clarified,
                System.currentTimeMillis() - start);
    }

    private record SkillOutcome(String answer, AgentAnswer.Meta meta) {
    }
}

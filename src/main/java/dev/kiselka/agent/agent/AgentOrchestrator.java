package dev.kiselka.agent.agent;

import dev.kiselka.agent.clarify.ClarificationStore;
import dev.kiselka.agent.db.DbHealth;
import dev.kiselka.agent.clarify.PendingClarification;
import dev.kiselka.agent.guard.InjectionGuard;
import dev.kiselka.agent.llm.ChatMessage;
import dev.kiselka.agent.llm.LlmClient;
import dev.kiselka.agent.llm.LlmException;
import dev.kiselka.agent.llm.LlmOptions;
import dev.kiselka.agent.memory.ConversationMemory;
import dev.kiselka.agent.parsing.ArgumentParser;
import dev.kiselka.agent.parsing.ParseResult;
import dev.kiselka.agent.router.RoutingDecision;
import dev.kiselka.agent.router.SkillRouter;
import dev.kiselka.agent.skill.Skill;
import dev.kiselka.agent.skill.SkillContext;
import dev.kiselka.agent.skill.SkillParameter;
import dev.kiselka.agent.skill.SkillResult;
import dev.kiselka.agent.skill.prompt.PromptSkill;
import dev.kiselka.agent.trace.RoutingTraceRecorder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Конвейер обработки одного сообщения с циклом уточнения:
 * <pre>
 * сообщение → роутер (LLM) → парсер аргументов (LLM) → навык (код или LLM) → ответ + саджесты
 *                 │                └─ не хватает данных → дозапрос → (ждём ответ)
 *                 │                        ↑ следующее сообщение сессии продолжает сбор
 *                 └─ не подошло → обычный ассистент (LLM)
 * </pre>
 * Незавершённый сбор хранится в {@link ClarificationStore}: пользователь отвечает
 * в несколько ходов, агент докапливает параметры, уважает лимит попыток и команду отмены.
 * Сбои LLM превращаются в понятный ответ, а не в 500-ку.
 * Каждый ход записывается в routing_trace ({@link RoutingTraceRecorder}) —
 * по БД видно, куда какое сообщение ушло.
 */
@Component
public class AgentOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(AgentOrchestrator.class);

    private static final List<String> CANCEL_PHRASES =
            List.of("отмена", "отмени", "отменить", "стоп", "забудь", "не надо", "cancel");

    private static final String INJECTION_ANSWER =
            "Запрос заблокирован защитой от prompt-инъекций. Не удалось подтвердить безопасность "
                    + "сообщения. Попробуй переформулировать запрос или повторить его позже.";

    private final InjectionGuard guard;
    private final SkillRouter router;
    private final ArgumentParser parser;
    private final dev.kiselka.agent.skill.SkillRegistry registry;
    private final ConversationMemory memory;
    private final ClarificationStore clarifyStore;
    private final ClarifyProperties clarifyProps;
    private final SuggestionsService suggestions;
    private final RoutingTraceRecorder trace;
    private final LlmClient llm;
    private final AssistantProperties assistantProps;
    private String assistantPrompt;

    public AgentOrchestrator(SkillRouter router, ArgumentParser parser,
                             dev.kiselka.agent.skill.SkillRegistry registry,
                             ConversationMemory memory, ClarificationStore clarifyStore,
                             ClarifyProperties clarifyProps, SuggestionsService suggestions,
                             RoutingTraceRecorder trace, LlmClient llm,
                             AssistantProperties assistantProps, InjectionGuard guard) {
        this.guard = guard;
        this.router = router;
        this.parser = parser;
        this.registry = registry;
        this.memory = memory;
        this.clarifyStore = clarifyStore;
        this.clarifyProps = clarifyProps;
        this.suggestions = suggestions;
        this.trace = trace;
        this.llm = llm;
        this.assistantProps = assistantProps;
    }

    public AgentAnswer handle(String sessionId, String userMessage) {
        return handle(sessionId, userMessage, () -> "");
    }

    public AgentAnswer handle(String sessionId, String userMessage, Supplier<String> facts) {
        long start = System.currentTimeMillis();
        // Проверяем до записи в память и до возобновления уточнений.
        var checked = guard.screen(userMessage);
        if (checked.isEmpty()) {
            AgentAnswer blocked = new AgentAnswer(INJECTION_ANSWER,
                    AgentAnswer.Meta.blocked("prompt-injection", elapsed(start)));
            trace.record(sessionId, "[заблокировано]", blocked);
            return blocked;
        }
        List<ChatMessage> history = rememberUserMessage(sessionId, userMessage);

        AgentAnswer answer;
        try {
            // предохранитель: при мёртвой БД не ждём таймаутов — уточнения
            // просто не восстанавливаются, ход идёт как новый
            Optional<PendingClarification> pending = DbHealth.isDown()
                    ? Optional.empty()
                    : clarifyStore.get(sessionId);
            answer = pending
                    .map(p -> resumePending(p, sessionId, userMessage, history, start, facts))
                    .orElseGet(() -> routeNew(sessionId, checked.orElseThrow(), history, start, facts));
        } catch (LlmException e) {
            log.warn("LLM недоступна: {}", e.getMessage());
            answer = new AgentAnswer("LLM сейчас недоступна: " + e.getMessage(),
                    AgentAnswer.Meta.error(elapsed(start)));
        } catch (Exception e) {
            // любой другой сбой (упавшая встроенная БД, диск...) — это ответ в чат
            // с HTTP 200, а не 500: чат-приложение должно показать причину
            log.error("Ход не удался", e);
            answer = new AgentAnswer(friendlyFailure(e), AgentAnswer.Meta.error(elapsed(start)));
        }

        rememberAnswer(sessionId, answer);
        trace.record(sessionId, userMessage, answer);
        return answer;
    }

    /** Сообщение пользователя в историю; БД недоступна — ход живёт только в памяти процесса. */
    private List<ChatMessage> rememberUserMessage(String sessionId, String userMessage) {
        if (DbHealth.isDown()) {
            return List.of(ChatMessage.user(userMessage));
        }
        try {
            memory.append(sessionId, ChatMessage.user(userMessage));
            List<ChatMessage> history = memory.history(sessionId);
            DbHealth.markUp();
            return history;
        } catch (Exception e) {
            DbHealth.markDown();
            log.warn("База недоступна, история хода не сохраняется: {}", e.getMessage());
            return List.of(ChatMessage.user(userMessage));
        }
    }

    /** Ответ агента в историю; БД недоступна — просто пропускаем сохранение. */
    private void rememberAnswer(String sessionId, AgentAnswer answer) {
        if (DbHealth.isDown()) {
            return;
        }
        try {
            memory.append(sessionId, ChatMessage.assistant(answer.answer()));
            DbHealth.markUp();
        } catch (Exception e) {
            DbHealth.markDown();
            log.warn("Ответ в базу не записан: {}", e.getMessage());
        }
    }

    /** Понятный текст вместо стек-трейса: БД и LLM — самые вероятные причины. */
    private String friendlyFailure(Exception e) {
        String message = String.valueOf(e.getMessage());
        if (message.contains("JDBC") || message.contains("Connection")
                || message.contains("поднялся") || message.contains("postgres")) {
            return "Локальная база агента не отвечает — ходы не сохраняются, но я всё ещё здесь. "
                    + "Перезапусти агента: закрой чат и запусти start-agent.sh из папки KiselkaAgent — "
                    + "встроенная база поднимется вместе с бэкендом, диалог продолжится.";
        }
        return "Ход не удался из-за внутренней ошибки: " + message
                + ". Попробуй ещё раз — если повторится, перезапусти агента (start-agent.sh).";
    }

    private AgentAnswer routeNew(String sessionId, InjectionGuard.CheckedMessage checked,
                                 List<ChatMessage> history, long start, Supplier<String> facts) {
        String userMessage = checked.text();
        RoutingDecision decision = router.routeChecked(checked, history);
        if (decision.isNone()) {
            String answer = directAnswer(history, facts);
            return new AgentAnswer(answer, AgentAnswer.Meta.assistant(
                    decision.confidence(), suggestions.suggest(userMessage, answer), elapsed(start)));
        }
        Skill skill = registry.byName(decision.skill()).orElse(null);
        if (skill == null) {
            log.warn("Роутер выбрал '{}', но навыка нет в реестре — отвечаю как ассистент", decision.skill());
            String answer = directAnswer(history, facts);
            return new AgentAnswer(answer, AgentAnswer.Meta.assistant(
                    decision.confidence(), suggestions.suggest(userMessage, answer), elapsed(start)));
        }
        return runSkill(skill, sessionId, userMessage, history, Map.of(), decision.confidence(), start);
    }

    /** Продолжение незавершённого сбора данных: ответ пользователя докапывает параметры. */
    private AgentAnswer resumePending(PendingClarification pending, String sessionId, String userMessage,
                                      List<ChatMessage> history, long start, Supplier<String> facts) {
        if (isCancelRequest(userMessage)) {
            clarifyClear(sessionId);
            log.info("Пользователь отменил уточнение по '{}'", pending.skillName());
            String answer = "Хорошо, отменил сбор данных по «" + pending.skillName()
                    + "». Спрашивай что-нибудь другое.";
            return new AgentAnswer(answer, AgentAnswer.Meta.cancelled(
                    pending.skillName(), suggestions.suggest(userMessage, answer), elapsed(start)));
        }

        Skill skill = registry.byName(pending.skillName()).orElse(null);
        if (skill == null) {
            log.warn("Навык '{}' пропал из реестра во время уточнения — отдаю запрос ассистенту", pending.skillName());
            clarifyClear(sessionId);
            String answer = directAnswer(history, facts);
            return new AgentAnswer(answer, AgentAnswer.Meta.assistant(
                    null, suggestions.suggest(userMessage, answer), elapsed(start)));
        }

        ParseResult result = parser.parseArguments(skill, userMessage, pending.collected());
        if (result.isComplete()) {
            clarifyClear(sessionId);
            log.info("Уточнение по '{}': все данные собраны за {} попыток", skill.name(), pending.attempts() + 1);
            return executeSkill(skill, sessionId, userMessage, history,
                    result.arguments(), pending.confidence(), start);
        }

        int nextAttempt = pending.attempts() + 1;
        if (nextAttempt > clarifyProps.maxAttempts()) {
            clarifyClear(sessionId);
            log.info("Уточнение по '{}': лимит попыток исчерпан, отменяю", skill.name());
            String answer = "Данные так и не собраны (" + String.join(", ", result.missing())
                    + "). Отменяю уточнение по «" + skill.name() + "» — попробуй начать заново.";
            return new AgentAnswer(answer, AgentAnswer.Meta.cancelled(
                    skill.name(), suggestions.suggest(userMessage, answer), elapsed(start)));
        }

        clarifySave(new PendingClarification(sessionId, skill.name(), pending.originalMessage(),
                result.arguments(), nextAttempt, pending.confidence()));
        return clarificationQuestion(skill, result.missing(), nextAttempt, pending.confidence(), start);
    }

    private AgentAnswer runSkill(Skill skill, String sessionId, String userMessage,
                                 List<ChatMessage> history, Map<String, Object> collected,
                                 double confidence, long start) {
        ParseResult result = parser.parseArguments(skill, userMessage, collected);
        if (!result.isComplete()) {
            log.info("Навык '{}': не хватает {}, запускаю дозапрос", skill.name(), result.missing());
            clarifySave(new PendingClarification(sessionId, skill.name(), userMessage,
                    result.arguments(), 1, confidence));
            return clarificationQuestion(skill, result.missing(), 1, confidence, start);
        }
        return executeSkill(skill, sessionId, userMessage, history, result.arguments(), confidence, start);
    }

    private AgentAnswer executeSkill(Skill skill, String sessionId, String userMessage,
                                     List<ChatMessage> history, Map<String, Object> arguments,
                                     double confidence, long start) {
        String skillType = skill instanceof PromptSkill ? "prompt" : "code";
        log.info("Запрос уходит навыку '{}' ({})", skill.name(), skillType);
        SkillResult result = skill.execute(new SkillContext(sessionId, userMessage, arguments, history));
        // мета навыка (вложения, промпт, флаги) объединяется с аргументами:
        // ключ "attachments" Meta превращает в список файлов для чата
        Map<String, Object> meta = new java.util.LinkedHashMap<>(arguments);
        if (result.meta() != null) {
            meta.putAll(result.meta());
        }
        return new AgentAnswer(result.text(), AgentAnswer.Meta.skill(
                skill.name(), skillType, confidence, meta,
                suggestions.suggest(userMessage, result.text()), elapsed(start)));
    }

    /** Уточняющий вопрос: чипы-подсказки собираются из примеров недостающих параметров. */
    private AgentAnswer clarificationQuestion(Skill skill, List<String> missing, int attempt,
                                              double confidence, long start) {
        log.info("Навык '{}': не хватает {}, попытка {} из {}", skill.name(), missing, attempt,
                clarifyProps.maxAttempts());
        String answer = "Чтобы выполнить навык «" + skill.name() + "», не хватает данных: "
                + String.join(", ", missing) + ". Уточни, пожалуйста.";
        List<String> hints = skill.parameters().stream()
                .filter(p -> missing.contains(p.name()))
                .map(SkillParameter::example)
                .filter(e -> e != null && !e.isBlank())
                .toList();
        return new AgentAnswer(answer, AgentAnswer.Meta.clarification(
                skill.name(), confidence, missing, hints, elapsed(start)));
    }

    /**
     * Системный промпт ассистента, дополненный реестром навыков: без этого модель
     * не знает, что агент умеет, и на вопрос «что ты умеешь» отвечает обобщённо,
     * а про «Утреннюю газету» вообще не знает. Реестр фиксирован после старта —
     * собираем промпт один раз и переиспользуем.
     */
    private String assistantSystemPrompt() {
        if (assistantPrompt == null) {
            assistantPrompt = assistantProps.systemPrompt()
                    + "\n\nТы — голос агента Kiselka. У агента есть набор навыков, их реестр:\n"
                    + registry.describeForRouter()
                    + "\nВ личном разделе есть команды «Моя память», «Мои документы», «Мои задачи». "
                    + "Для справки предложи написать «Личный раздел». Не утверждай, что изменил память, "
                    + "прочитал файл или создал задачу, если ответ формируешь в обычном диалоге."
                    + "\nПравила ответов:\n"
                    + "- Если пользователь спрашивает, что ты умеешь, какие у тебя навыки или функции — "
                    + "перечисли навыки из реестра выше (название — суть в одну строку) и предложи попробовать.\n"
                    + "- Навык newspaper называй «Утренняя газета»: подписка на рубрики (погода, новости, "
                    + "курсы валют), утренний выпуск с печатью на принтере, команды «настрой газету», "
                    + "«напечатай газету сейчас», «покажи последний выпуск».\n"
                    + "- Не выдумывай навыков, которых нет в реестре: если просят то, чего ты не умеешь, "
                    + "скажи прямо и предложи ближайшее из списка.";
        }
        return assistantPrompt;
    }

    private String directAnswer(List<ChatMessage> history, Supplier<String> facts) {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(ChatMessage.system(assistantSystemPrompt()));
        String context = facts.get();
        if (!context.isBlank()) {
            messages.add(ChatMessage.user(context));
        }
        messages.addAll(history);
        return llm.complete(messages, LlmOptions.of(0.3));
    }

    private boolean isCancelRequest(String userMessage) {
        String lower = userMessage.toLowerCase(Locale.ROOT).trim();
        return CANCEL_PHRASES.stream().anyMatch(lower::contains);
    }


    /** save уточнения с предохранителем: БД недоступна — ход идёт без дозапроса. */
    private void clarifySave(PendingClarification pending) {
        if (DbHealth.isDown()) {
            return;
        }
        try {
            clarifyStore.save(pending);
            DbHealth.markUp();
        } catch (Exception e) {
            DbHealth.markDown();
            log.warn("Уточнение не сохранено в базу: {}", e.getMessage());
        }
    }

    /** clear уточнения с предохранителем: молча пропускаем при мёртвой БД. */
    private void clarifyClear(String sessionId) {
        if (DbHealth.isDown()) {
            return;
        }
        try {
            clarifyStore.clear(sessionId);
            DbHealth.markUp();
        } catch (Exception e) {
            DbHealth.markDown();
            log.warn("Уточнение не отменено в базе: {}", e.getMessage());
        }
    }

    private long elapsed(long start) {
        return System.currentTimeMillis() - start;
    }
}

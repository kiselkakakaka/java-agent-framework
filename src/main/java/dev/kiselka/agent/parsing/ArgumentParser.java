package dev.kiselka.agent.parsing;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.kiselka.agent.llm.ChatMessage;
import dev.kiselka.agent.llm.LlmClient;
import dev.kiselka.agent.llm.LlmOptions;
import dev.kiselka.agent.skill.Skill;
import dev.kiselka.agent.skill.SkillParameter;
import dev.kiselka.agent.util.JsonUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Извлечение аргументов навыка из естественного языка через LLM.
 * <p>
 * Возвращает {@link ParseResult}: собранные аргументы + список недостающих
 * обязательных. Умеет докапливать значения в несколько ходов — уже собранные
 * аргументы передаются повторным вызовом и помечаются в промпте как известные.
 */
@Component
public class ArgumentParser {

    private static final Logger log = LoggerFactory.getLogger(ArgumentParser.class);

    private static final String SYSTEM_PROMPT = """
            Извлеки значения аргументов навыка "%s" из сообщения пользователя.

            Схема аргументов:
            %s

            Правила:
            - Верни ТОЛЬКО JSON-объект вида {"имя_аргумента": значение} без пояснений и markdown.
            - Типы значений: string, number, boolean — как указано в схеме.
            - Аргументы с пометкой [уже известно] извлекать не нужно — они собраны ранее.
            - Необязательный аргумент, которого нет в сообщении, просто не включай в JSON.
            - ОБЯЗАТЕЛЬНЫЙ аргумент, которого нет в сообщении, не выдумывай.""";

    private final LlmClient llm;
    private final ObjectMapper mapper;

    public ArgumentParser(LlmClient llm, ObjectMapper mapper) {
        this.llm = llm;
        this.mapper = mapper;
    }

    public ParseResult parseArguments(Skill skill, String userMessage) {
        return parseArguments(skill, userMessage, Map.of());
    }

    /**
     * @param alreadyCollected аргументы, собранные в предыдущих ходах уточнения
     */
    public ParseResult parseArguments(Skill skill, String userMessage, Map<String, Object> alreadyCollected) {
        List<SkillParameter> params = skill.parameters();
        Map<String, Object> collected = alreadyCollected == null ? Map.of() : alreadyCollected;
        if (params.isEmpty()) {
            return new ParseResult(Map.copyOf(collected), List.of());
        }

        String raw = llm.complete(
                List.of(
                        ChatMessage.system(SYSTEM_PROMPT.formatted(skill.name(), describeSchema(params, collected))),
                        ChatMessage.user(userMessage)),
                LlmOptions.of(0.1));

        Map<String, Object> extracted = readJsonQuietly(raw);
        Map<String, Object> merged = merge(collected, extracted, params);
        List<String> missing = params.stream()
                .filter(SkillParameter::required)
                .filter(p -> !merged.containsKey(p.name()))
                .map(SkillParameter::name)
                .toList();

        log.debug("Навык '{}': аргументы {}, не хватает {}", skill.name(), merged, missing);
        return new ParseResult(Map.copyOf(merged), missing);
    }

    private String describeSchema(List<SkillParameter> params, Map<String, Object> collected) {
        StringBuilder sb = new StringBuilder();
        for (SkillParameter p : params) {
            sb.append("- ").append(p.name()).append(" (").append(p.type()).append(", ")
                    .append(p.required() ? "ОБЯЗАТЕЛЬНЫЙ" : "необязательный").append(')');
            if (p.description() != null && !p.description().isBlank()) {
                sb.append(": ").append(p.description());
            }
            if (collected.containsKey(p.name())) {
                sb.append(" [уже известно: ").append(collected.get(p.name())).append(']');
            } else if (p.example() != null && !p.example().isBlank()) {
                sb.append(" [пример: ").append(p.example()).append(']');
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    /** Мусорный ответ LLM не роняет диалог: считаем, что новых значений нет. */
    private Map<String, Object> readJsonQuietly(String raw) {
        try {
            return mapper.readValue(JsonUtils.extractJson(raw), new TypeReference<>() {
            });
        } catch (Exception e) {
            log.warn("LLM вернула нечитаемые аргументы: {}", e.getMessage());
            return Map.of();
        }
    }

    private Map<String, Object> merge(Map<String, Object> collected,
                                      Map<String, Object> extracted,
                                      List<SkillParameter> params) {
        Map<String, Object> merged = new LinkedHashMap<>(collected);
        for (SkillParameter p : params) {
            if (collected.containsKey(p.name())) {
                continue;
            }
            Object value = extracted.get(p.name());
            if (value == null || (value instanceof String s && s.isBlank())) {
                continue;
            }
            merged.put(p.name(), value);
        }
        return merged;
    }
}

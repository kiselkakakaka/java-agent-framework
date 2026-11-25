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
 * Схема аргументов берётся у навыка, значения возвращаются строгим JSON,
 * обязательные поля валидируются — недостающее превращается в запрос на уточнение.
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
            - Необязательный аргумент, которого нет в сообщении, просто не включай в JSON.
            - ОБЯЗАТЕЛЬНЫЙ аргумент, которого нет в сообщении, не выдумывай.""";

    private final LlmClient llm;
    private final ObjectMapper mapper;

    public ArgumentParser(LlmClient llm, ObjectMapper mapper) {
        this.llm = llm;
        this.mapper = mapper;
    }

    /**
     * Возвращает аргументы навыка, извлечённые из сообщения пользователя.
     *
     * @throws MissingArgumentsException если не хватает обязательных аргументов
     */
    public Map<String, Object> parseArguments(Skill skill, String userMessage) {
        List<SkillParameter> params = skill.parameters();
        if (params.isEmpty()) {
            return Map.of();
        }

        StringBuilder schema = new StringBuilder();
        for (SkillParameter p : params) {
            schema.append("- ").append(p.name()).append(" (").append(p.type()).append(", ")
                    .append(p.required() ? "ОБЯЗАТЕЛЬНЫЙ" : "необязательный").append(")")
                    .append(p.description().isBlank() ? "" : ": " + p.description())
                    .append('\n');
        }

        String raw = llm.complete(
                List.of(
                        ChatMessage.system(SYSTEM_PROMPT.formatted(skill.name(), schema)),
                        ChatMessage.user(userMessage)),
                LlmOptions.of(0.1));

        Map<String, Object> parsed = readJson(raw);
        Map<String, Object> filtered = filterBySchema(parsed, params);
        List<String> missing = params.stream()
                .filter(SkillParameter::required)
                .filter(p -> !filtered.containsKey(p.name()))
                .map(SkillParameter::name)
                .toList();
        if (!missing.isEmpty()) {
            throw new MissingArgumentsException(skill.name(), missing);
        }

        log.debug("Навык '{}': аргументы {}", skill.name(), filtered);
        return filtered;
    }

    private Map<String, Object> readJson(String raw) {
        try {
            return mapper.readValue(JsonUtils.extractJson(raw), new TypeReference<>() {
            });
        } catch (Exception e) {
            throw new IllegalStateException("LLM вернула нечитаемые аргументы: " + e.getMessage(), e);
        }
    }

    private Map<String, Object> filterBySchema(Map<String, Object> parsed, List<SkillParameter> params) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (SkillParameter p : params) {
            Object value = parsed.get(p.name());
            if (value == null || (value instanceof String s && s.isBlank())) {
                continue;
            }
            result.put(p.name(), value);
        }
        return result;
    }
}

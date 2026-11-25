package dev.kiselka.agent.agent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.kiselka.agent.llm.ChatMessage;
import dev.kiselka.agent.llm.LlmClient;
import dev.kiselka.agent.llm.LlmOptions;
import dev.kiselka.agent.util.JsonUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Динамические подсказки-чипы: LLM предлагает 2-3 коротких продолжения
 * диалога после каждого ответа. Любая ошибка — просто пустой список,
 * чипы не ломают основной ответ.
 */
@Component
public class SuggestionsService {

    private static final Logger log = LoggerFactory.getLogger(SuggestionsService.class);

    private static final String SYSTEM_PROMPT = """
            Ты помогаешь вести диалог с AI-агентом. Придумай %d коротких подсказок
            (до 6 слов каждая) — что пользователь естественно спросил бы или ответил
            дальше после последнего обмена. Без повторов по смыслу.
            Верни ТОЛЬКО JSON-массив строк, без пояснений и markdown.""";

    private final LlmClient llm;
    private final ObjectMapper mapper;
    private final SuggestionsProperties props;

    public SuggestionsService(LlmClient llm, ObjectMapper mapper, SuggestionsProperties props) {
        this.llm = llm;
        this.mapper = mapper;
        this.props = props;
    }

    public List<String> suggest(String lastUserMessage, String lastAnswer) {
        if (!props.enabled() || lastAnswer == null || lastAnswer.isBlank()) {
            return List.of();
        }
        try {
            String raw = llm.complete(
                    List.of(
                            ChatMessage.system(SYSTEM_PROMPT.formatted(props.count())),
                            ChatMessage.user("Сообщение пользователя: " + lastUserMessage
                                    + "\nОтвет ассистента: " + lastAnswer)),
                    LlmOptions.of(0.7));
            List<String> parsed = mapper.readValue(JsonUtils.extractJson(raw), new TypeReference<>() {
            });
            return parsed.stream()
                    .filter(s -> s != null && !s.isBlank())
                    .limit(props.count())
                    .toList();
        } catch (Exception e) {
            log.debug("Саджесты не сгенерировались: {}", e.getMessage());
            return List.of();
        }
    }
}

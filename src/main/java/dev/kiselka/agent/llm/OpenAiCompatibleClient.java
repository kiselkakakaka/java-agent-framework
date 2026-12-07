package dev.kiselka.agent.llm;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Реализация {@link LlmClient} поверх любого OpenAI-совместимого API.
 * Локальная Ollama, vLLM или облачный провайдер — разница только в base-url и модели.
 */
@Component
public class OpenAiCompatibleClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleClient.class);

    private final RestClient rest;
    private final LlmProperties props;

    public OpenAiCompatibleClient(LlmProperties props) {
        this.props = props;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(props.timeoutSeconds()));
        factory.setReadTimeout(Duration.ofSeconds(props.timeoutSeconds()));
        this.rest = RestClient.builder()
                .baseUrl(props.baseUrl())
                .requestFactory(factory)
                .build();
        log.info("LLM-клиент: base-url={}, model={}", props.baseUrl(), props.model());
        if (props.apiKey() == null || props.apiKey().isBlank()) {
            log.warn("Ключ LLM не задан: переменные окружения AGENT_LLM_API_KEY или ZAI_API_KEY пусты. "
                    + "Запросы к облачной LLM упадут с 401 — задай ключ или переключись на локальную Ollama "
                    + "(AGENT_LLM_BASE_URL=http://localhost:11434/v1)");
        }
    }

    @Override
    public String complete(List<ChatMessage> messages, LlmOptions options) {
        Map<String, Object> body = Map.of(
                "model", props.model(),
                "messages", messages,
                "temperature", options.temperature());

        try {
            OpenAiResponse response = rest.post()
                    .uri("/chat/completions")
                    .headers(headers -> {
                        if (props.apiKey() != null && !props.apiKey().isBlank()) {
                            headers.set("Authorization", "Bearer " + props.apiKey());
                        }
                    })
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .toEntity(OpenAiResponse.class)
                    .getBody();

            if (response == null || response.choices() == null || response.choices().isEmpty()) {
                throw new LlmException("LLM вернула пустой ответ");
            }
            String content = response.choices().get(0).message().content();
            // Гибридные модели (Qwen3/Qwen3.5 через Ollama) могут выдавать цепочку
            // размышлений в <think>...</think>: каркасу она не нужна и ломает
            // JSON-парсинг роутера и парсера — срезаем. Для остальных моделей no-op.
            if (content != null && content.contains("<think>")) {
                content = content.replaceAll("(?s)<think>.*?</think>", "").trim();
                log.debug("Срезан блок <think> из ответа модели");
            }
            return content;
        } catch (RestClientException e) {
            log.error("Ошибка вызова LLM: {}", e.getMessage());
            throw new LlmException("Не удалось обратиться к LLM: " + e.getMessage(), e);
        }
    }

    record OpenAiResponse(List<Choice> choices) {
    }

    record Choice(Message message) {
    }

    record Message(String role, String content) {
    }
}

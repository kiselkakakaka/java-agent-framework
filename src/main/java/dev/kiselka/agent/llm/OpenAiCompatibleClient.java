package dev.kiselka.agent.llm;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.UnknownContentTypeException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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
        log.info("LLM-клиент: base-url={}, model={}, think-mode={}",
                props.baseUrl(), props.model(),
                props.thinkMode() == null || props.thinkMode().isBlank() ? "auto" : props.thinkMode());
        if (props.apiKey() == null || props.apiKey().isBlank()) {
            log.warn("Ключ LLM не задан: переменные окружения AGENT_LLM_API_KEY или ZAI_API_KEY пусты. "
                    + "Запросы к облачной LLM упадут с 401 — задай ключ или переключись на локальную Ollama "
                    + "(AGENT_LLM_BASE_URL=http://localhost:11434/v1)");
        }
    }

    @Override
    public String complete(List<ChatMessage> messages, LlmOptions options) {
        List<ChatMessage> effective = applyThinkMode(messages);
        // think-mode=off: размышления гибридных моделей выключены. Qwen3.5 мягкий
        // переключатель /no_think игнорирует (проверено на Ollama), поэтому на Ollama
        // дополнительно шлём reasoning_effort=none — Ollama маппит его на полное
        // отключение цепочки мыслей. Облачным провайдерам reasoning_effort не
        // отправляем: у них другая семантика параметра и риск 400.
        boolean thinkOff = "off".equalsIgnoreCase(props.thinkMode());
        boolean ollamaBase = props.baseUrl().toLowerCase(Locale.ROOT).contains("11434")
                || props.baseUrl().toLowerCase(Locale.ROOT).contains("ollama");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", props.model());
        body.put("messages", effective);
        body.put("temperature", options.temperature());
        if (props.reasoningEffort() != null && !props.reasoningEffort().isBlank()) {
            // явная настройка побеждает: сила размышлений (none/low/medium/high)
            body.put("reasoning_effort", props.reasoningEffort());
        } else if (thinkOff && ollamaBase) {
            body.put("reasoning_effort", "none");
        }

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
        } catch (UnknownContentTypeException e) {
            // У Ollama ответы на ошибки идут как application/octet-stream: стандартный
            // парсер падает с криптичной ошибкой вместо текста проблемы — показываем тело
            log.error("Ошибка вызова LLM: {}", e.getMessage());
            throw new LlmException("LLM вернула нестандартный ответ ("
                    + e.getContentType() + "): " + snippet(new String(e.getResponseBody(), StandardCharsets.UTF_8)), e);
        } catch (HttpStatusCodeException e) {
            log.error("Ошибка вызова LLM: {} {}", e.getStatusCode(), e.getResponseBodyAsString());
            throw new LlmException("LLM вернула " + e.getStatusCode()
                    + ": " + snippet(e.getResponseBodyAsString()), e);
        } catch (RestClientException e) {
            log.error("Ошибка вызова LLM: {}", e.getMessage());
            throw new LlmException("Не удалось обратиться к LLM: " + e.getMessage(), e);
        }
    }

    /**
     * think-mode=off: мягкий переключатель /no_think в системном промпте.
     * Гибридные модели Qwen3/3.5 по нему пропускают цепочку мыслей и отвечают
     * сразу — заметно быстрее на локальном инференсе. Остальные модели просто
     * видят лишнюю строку в системном промпте, на качество ответа это не влияет.
     */
    private List<ChatMessage> applyThinkMode(List<ChatMessage> messages) {
        if (!"off".equalsIgnoreCase(props.thinkMode()) || messages.isEmpty()) {
            return messages;
        }
        ChatMessage first = messages.get(0);
        if (!"system".equals(first.role()) || first.content().contains("/no_think")) {
            return messages;
        }
        List<ChatMessage> copy = new ArrayList<>(messages);
        copy.set(0, ChatMessage.system(first.content() + "\n\n/no_think"));
        return copy;
    }

    // reasoning: «размышляющие» модели отдают мысли отдельным полем рядом с content
    @JsonIgnoreProperties(ignoreUnknown = true)
    record OpenAiResponse(List<Choice> choices) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Choice(Message message) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Message(String role, String content) {
    }

    private static String snippet(String raw) {
        if (raw == null) {
            return "";
        }
        String t = raw.strip();
        return t.length() > 300 ? t.substring(0, 300) + "…" : t;
    }
}

package dev.kiselka.agent.llm;

/**
 * Ошибка обращения к LLM: сеть, таймаут, некорректный ответ.
 */
public class LlmException extends RuntimeException {

    public LlmException(String message) {
        super(message);
    }

    public LlmException(String message, Throwable cause) {
        super(message, cause);
    }
}

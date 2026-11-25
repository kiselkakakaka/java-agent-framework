package dev.kiselka.agent.llm;

import java.util.List;

/**
 * Абстракция над LLM. Каркас работает с любым OpenAI-совместимым API
 * (Ollama, vLLM, OpenAI и др.) — реализация одна, меняется только конфиг.
 */
public interface LlmClient {

    /**
     * Отправляет сообщения в LLM и возвращает текст ответа.
     *
     * @throws LlmException если сервис недоступен или вернул некорректный ответ
     */
    String complete(List<ChatMessage> messages, LlmOptions options);
}

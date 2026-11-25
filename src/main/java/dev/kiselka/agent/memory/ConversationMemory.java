package dev.kiselka.agent.memory;

import dev.kiselka.agent.llm.ChatMessage;

import java.util.List;

/**
 * Память диалога агента. Базовая реализация — в памяти процесса;
 * интерфейс оставлен для подключения персистентных хранилищ (БД, Redis).
 */
public interface ConversationMemory {

    void append(String sessionId, ChatMessage message);

    /** История диалога сессии в хронологическом порядке. */
    List<ChatMessage> history(String sessionId);
}

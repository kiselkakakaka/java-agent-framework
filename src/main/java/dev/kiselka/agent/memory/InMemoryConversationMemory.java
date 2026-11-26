package dev.kiselka.agent.memory;

import dev.kiselka.agent.llm.ChatMessage;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Память диалога в памяти процесса — для юнит-тестов и локальной отладки без БД.
 * В приложении работает персистентная {@code JdbcConversationMemory} (PostgreSQL).
 */
public class InMemoryConversationMemory implements ConversationMemory {

    private final Map<String, Deque<ChatMessage>> sessions = new ConcurrentHashMap<>();
    private final MemoryProperties props;

    public InMemoryConversationMemory(MemoryProperties props) {
        this.props = props;
    }

    @Override
    public void append(String sessionId, ChatMessage message) {
        Deque<ChatMessage> window = sessions.computeIfAbsent(sessionId, id -> new ArrayDeque<>());
        synchronized (window) {
            window.addLast(message);
            int max = Math.max(2, props.maxMessages());
            while (window.size() > max) {
                window.removeFirst();
            }
        }
    }

    @Override
    public List<ChatMessage> history(String sessionId) {
        Deque<ChatMessage> window = sessions.get(sessionId);
        if (window == null) {
            return List.of();
        }
        synchronized (window) {
            return List.copyOf(window);
        }
    }
}

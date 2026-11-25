package dev.kiselka.agent.memory;

import dev.kiselka.agent.llm.ChatMessage;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Память диалога в памяти процесса: окно последних сообщений на каждую сессию.
 * Перезапуск приложения сбрасывает контекст — для персистентности
 * реализуйте {@link ConversationMemory} поверх БД или Redis.
 */
@Component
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

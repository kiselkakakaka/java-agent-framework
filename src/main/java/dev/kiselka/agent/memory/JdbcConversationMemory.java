package dev.kiselka.agent.memory;

import dev.kiselka.agent.llm.ChatMessage;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.List;

/**
 * Память диалога в PostgreSQL: переписка хранится в таблице chat_message
 * и переживает перезапуск приложения. В контекст LLM отдаётся окно последних
 * сообщений (agent.memory.max-messages), в БД — вся история сессии.
 */
@Component
public class JdbcConversationMemory implements ConversationMemory {

    private final JdbcTemplate jdbc;
    private final MemoryProperties props;

    public JdbcConversationMemory(JdbcTemplate jdbc, MemoryProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    @Override
    public void append(String sessionId, ChatMessage message) {
        ensureSession(sessionId);
        jdbc.update("INSERT INTO chat_message (session_id, role, content) VALUES (?, ?, ?)",
                sessionId, message.role(), message.content());
    }

    @Override
    public List<ChatMessage> history(String sessionId) {
        int window = Math.max(2, props.maxMessages());
        List<ChatMessage> latest = jdbc.query(
                "SELECT role, content FROM chat_message WHERE session_id = ? ORDER BY id DESC LIMIT ?",
                (rs, i) -> new ChatMessage(rs.getString("role"), rs.getString("content")),
                sessionId, window);
        Collections.reverse(latest);
        return latest;
    }

    private void ensureSession(String sessionId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM chat_session WHERE id = ?", Integer.class, sessionId);
        if (count != null && count == 0) {
            jdbc.update("INSERT INTO chat_session (id) VALUES (?)", sessionId);
        }
    }
}

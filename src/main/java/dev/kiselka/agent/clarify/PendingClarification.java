package dev.kiselka.agent.clarify;

import java.util.Map;

/**
 * Незавершённый сбор данных для навыка: агент переспросил пользователя
 * и ждёт ответа в следующем сообщении этой сессии.
 */
public record PendingClarification(
        String sessionId,
        String skillName,
        String originalMessage,
        Map<String, Object> collected,
        int attempts,
        double confidence
) {
}

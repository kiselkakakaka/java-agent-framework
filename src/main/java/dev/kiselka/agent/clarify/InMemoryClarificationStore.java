package dev.kiselka.agent.clarify;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Хранилище уточнений в памяти процесса — для юнит-тестов и локальной отладки без БД.
 * В приложении работает персистентный {@code JdbcClarificationStore} (PostgreSQL).
 */
public class InMemoryClarificationStore implements ClarificationStore {

    private final Map<String, PendingClarification> pending = new ConcurrentHashMap<>();

    @Override
    public Optional<PendingClarification> get(String sessionId) {
        return Optional.ofNullable(pending.get(sessionId));
    }

    @Override
    public void save(PendingClarification clarification) {
        pending.put(clarification.sessionId(), clarification);
    }

    @Override
    public void clear(String sessionId) {
        pending.remove(sessionId);
    }
}

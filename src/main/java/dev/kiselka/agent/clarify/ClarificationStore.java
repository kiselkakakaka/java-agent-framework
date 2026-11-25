package dev.kiselka.agent.clarify;

import java.util.Optional;

/**
 * Хранилище незавершённых уточнений по сессиям. Базовая реализация — в памяти
 * процесса; для масштабирования замените на Redis/БД — интерфейс тот же.
 */
public interface ClarificationStore {

    Optional<PendingClarification> get(String sessionId);

    void save(PendingClarification pending);

    void clear(String sessionId);
}

package dev.kiselka.agent.newspaper;

import java.time.Instant;
import java.time.LocalDate;

/**
 * Один выпуск газеты (строка таблицы newspaper_issue): текст от LLM,
 * HTML-версия для просмотра в браузере и статус печати.
 */
public record IssueRecord(
        long id,
        LocalDate issueDate,
        String sections,
        String content,
        String contentHtml,
        boolean printed,
        String printStatus,
        Instant createdAt
) {
}

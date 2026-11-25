package dev.kiselka.agent.web;

import jakarta.validation.constraints.NotBlank;

/**
 * Запрос в чат: сообщение пользователя и id сессии (генерируется, если не передан).
 */
public record ChatRequest(String sessionId, @NotBlank String message) {
}

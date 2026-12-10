package dev.kiselka.agent.profile;

import java.time.Instant;

/**
 * Профиль пользователя газеты: город (для актуальных данных — погода,
 * локальные новости) и вкусы (что любит/не любит — для персонализации
 * выпуска ведущим-редактором). Поля nullable: заполняются постепенно,
 * из ответов на уточняющие вопросы при первом запуске газеты.
 *
 * @param city     город пользователя («Казань»)
 * @param likes    что пользователь любит читать («технологии, космос»)
 * @param dislikes что пользователь не любит («спорт, шоу-бизнес»)
 */
public record UserProfile(
        String city,
        String likes,
        String dislikes,
        Instant updatedAt
) {
    /** Человекочитаемая строка профиля для промпта ведущего-редактора. */
    public String asPromptText() {
        StringBuilder sb = new StringBuilder();
        if (city != null && !city.isBlank()) {
            sb.append("Читатель живёт в ").append(city.strip()).append(". ");
        }
        if (likes != null && !likes.isBlank()) {
            sb.append("Читатель любит: ").append(likes.strip()).append(". ");
        }
        if (dislikes != null && !dislikes.isBlank()) {
            sb.append("Читатель не любит: ").append(dislikes.strip()).append(". ");
        }
        return sb.toString().strip();
    }

    public boolean isEmpty() {
        return (city == null || city.isBlank())
                && (likes == null || likes.isBlank())
                && (dislikes == null || dislikes.isBlank());
    }
}

package dev.kiselka.agent.newspaper;

import dev.kiselka.agent.llm.ChatMessage;
import dev.kiselka.agent.llm.LlmClient;
import dev.kiselka.agent.llm.LlmException;
import dev.kiselka.agent.llm.LlmOptions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Редактор выпуска: промпт собирается из снимков рубрик, LLM пишет текст,
 * при недоступности LLM выпуск собирается черновой вёрсткой.
 */
class NewspaperComposerTest {

    private final LlmClient llm = Mockito.mock(LlmClient.class);
    private final NewspaperComposer composer = new NewspaperComposer(llm);

    private final List<SectionSnapshot> snapshots = List.of(
            SectionSnapshot.ok("weather", "Погода", "Погода (Москва): сейчас +12°C, ясно.", Instant.now()),
            SectionSnapshot.error("news", "Новости", "лента недоступна", Instant.now()));

    @Test
    void llmWritesTheIssueFromSectionData() {
        when(llm.complete(anyList(), any())).thenReturn("ДОБРОЕ УТРО! ВЫПУСК ГОТОВ.");

        NewspaperComposer.ComposeResult result = composer.compose(LocalDate.of(2026, 11, 26), snapshots);

        assertThat(result.text()).isEqualTo("ДОБРОЕ УТРО! ВЫПУСК ГОТОВ.");
        assertThat(result.generatedByLlm()).isTrue();
        assertThat(result.html())
                .contains("УТРЕННЯЯ ГАЗЕТА")
                .contains("26 ноября 2026")
                .contains("ДОБРОЕ УТРО! ВЫПУСК ГОТОВ.");
    }

    @Test
    void promptContainsEverySectionWithHonestErrors() {
        when(llm.complete(anyList(), any())).thenReturn("выпуск");

        composer.compose(LocalDate.of(2026, 11, 26), snapshots);

        ArgumentCaptor<List<ChatMessage>> captor = ArgumentCaptor.forClass(List.class);
        verify(llm).complete(captor.capture(), any(LlmOptions.class));
        List<ChatMessage> messages = captor.getValue();
        assertThat(messages).hasSize(2);
        assertThat(messages.get(0).content())
                .contains("редактор утренней газеты")
                .contains("не выдумывай");
        assertThat(messages.get(1).content())
                .contains("Выпуск на")
                .contains("26 ноября 2026")
                .contains("=== ПОГОДА ===")
                .contains("Погода (Москва): сейчас +12°C, ясно.")
                .contains("=== НОВОСТИ ===")
                .contains("Данные не поступили: лента недоступна");
    }

    @Test
    void editorPromptIncludesReaderProfile() {
        ArgumentCaptor<List<ChatMessage>> captor = ArgumentCaptor.forClass(List.class);
        when(llm.complete(anyList(), any())).thenReturn("выпуск");

        composer.compose(LocalDate.of(2026, 11, 26), snapshots,
                java.util.Optional.of(new dev.kiselka.agent.profile.UserProfile(
                        "Казань", "технологии и космос", "спорт", null)));

        verify(llm).complete(captor.capture(), any(LlmOptions.class));
        assertThat(captor.getValue().get(0).content())
                .contains("живёт в Казань")
                .contains("любит: технологии и космос")
                .contains("не любит: спорт")
                .contains("Персонализация");
    }

    @Test
    void editorPromptStaysGenericWithoutProfile() {
        assertThat(composer.editorPrompt(java.util.Optional.empty()))
                .isEqualTo(composer.editorPrompt(java.util.Optional.of(
                        new dev.kiselka.agent.profile.UserProfile("", "", "", null))))
                .doesNotContain("Персонализация");
    }

    @Test
    void fallbackDraftWhenLlmIsDown() {
        when(llm.complete(anyList(), any())).thenThrow(new LlmException("LLM недоступна"));

        NewspaperComposer.ComposeResult result = composer.compose(LocalDate.of(2026, 11, 26), snapshots);

        assertThat(result.generatedByLlm()).isFalse();
        assertThat(result.text())
                .contains("ПОГОДА")
                .contains("Погода (Москва): сейчас +12°C, ясно.")
                .contains("НОВОСТИ")
                .contains("Данные не поступили: лента недоступна")
                .contains("черновая сборка");
        assertThat(result.html()).contains("УТРЕННЯЯ ГАЗЕТА");
    }
}

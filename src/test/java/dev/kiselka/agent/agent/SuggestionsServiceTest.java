package dev.kiselka.agent.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.kiselka.agent.llm.LlmClient;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

class SuggestionsServiceTest {

    private final LlmClient llm = Mockito.mock(LlmClient.class);
    private final SuggestionsService service =
            new SuggestionsService(llm, new ObjectMapper(), new SuggestionsProperties(true, 3));

    @Test
    void parsesJsonArrayOfSuggestions() {
        when(llm.complete(anyList(), any()))
                .thenReturn("```json\n[\"Спроси про навыки\", \"Оформи заявку\"]\n```");

        List<String> suggestions = service.suggest("привет", "Привет! Чем помочь?");

        assertThat(suggestions).containsExactly("Спроси про навыки", "Оформи заявку");
    }

    @Test
    void garbageResponseYieldsEmptyList() {
        when(llm.complete(anyList(), any())).thenReturn("никакого json тут нет");

        assertThat(service.suggest("a", "b")).isEmpty();
    }

    @Test
    void disabledServiceSkipsLlmCall() {
        SuggestionsService disabled = new SuggestionsService(
                llm, new ObjectMapper(), new SuggestionsProperties(false, 3));

        assertThat(disabled.suggest("a", "b")).isEmpty();
        Mockito.verifyNoInteractions(llm);
    }
}

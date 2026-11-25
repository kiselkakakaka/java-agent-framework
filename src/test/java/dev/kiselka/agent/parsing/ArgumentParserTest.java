package dev.kiselka.agent.parsing;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.kiselka.agent.llm.ChatMessage;
import dev.kiselka.agent.llm.LlmClient;
import dev.kiselka.agent.skill.Skill;
import dev.kiselka.agent.skill.builtin.DemoOrderSkill;
import dev.kiselka.agent.skill.builtin.EchoSkill;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

class ArgumentParserTest {

    private final LlmClient llm = Mockito.mock(LlmClient.class);
    private final ArgumentParser parser = new ArgumentParser(llm, new ObjectMapper());
    private final EchoSkill echo = new EchoSkill();

    @Test
    void extractsRequiredArgumentFromMessage() {
        when(llm.complete(anyList(), any()))
                .thenReturn("Вот аргументы: {\"text\": \"привет, мир\"}");

        ParseResult result = parser.parseArguments(echo, "Повтори: привет, мир");

        assertThat(result.isComplete()).isTrue();
        assertThat(result.arguments()).containsEntry("text", "привет, мир");
    }

    @Test
    void reportsMissingNamesWhenRequiredArgumentAbsent() {
        when(llm.complete(anyList(), any())).thenReturn("{}");

        ParseResult result = parser.parseArguments(echo, "здесь вообще нет текста");

        assertThat(result.isComplete()).isFalse();
        assertThat(result.missing()).containsExactly("text");
        assertThat(result.arguments()).isEmpty();
    }

    @Test
    void skillWithoutParametersSkipsLlmCall() {
        Skill noArgs = new EchoSkill() {
            @Override
            public List<dev.kiselka.agent.skill.SkillParameter> parameters() {
                return List.of();
            }
        };

        ParseResult result = parser.parseArguments(noArgs, "любое сообщение");

        assertThat(result.isComplete()).isTrue();
        assertThat(result.arguments()).isEmpty();
        Mockito.verifyNoInteractions(llm);
    }

    @Test
    void mergesCollectedArgumentsAcrossTurns() {
        DemoOrderSkill order = new DemoOrderSkill();
        Map<String, Object> collected = Map.of("name", "Клим");
        when(llm.complete(anyList(), any())).thenReturn("{\"contact\": \"@kiselka\"}");

        ParseResult result = parser.parseArguments(order, "контакт @kiselka", collected);

        assertThat(result.arguments())
                .containsEntry("name", "Клим")
                .containsEntry("contact", "@kiselka");
        assertThat(result.missing()).containsExactly("topic");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ChatMessage>> captor =
                ArgumentCaptor.forClass((Class<List<ChatMessage>>) (Class<?>) List.class);
        Mockito.verify(llm).complete(captor.capture(), any());
        assertThat(captor.getValue().get(0).content()).contains("[уже известно: Клим]");
    }
}

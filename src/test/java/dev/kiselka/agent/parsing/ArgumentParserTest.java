package dev.kiselka.agent.parsing;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.kiselka.agent.llm.LlmClient;
import dev.kiselka.agent.skill.Skill;
import dev.kiselka.agent.skill.builtin.EchoSkill;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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

        Map<String, Object> args = parser.parseArguments(echo, "Повтори: привет, мир");

        assertThat(args).containsEntry("text", "привет, мир");
    }

    @Test
    void throwsWithMissingNamesWhenRequiredArgumentAbsent() {
        when(llm.complete(anyList(), any())).thenReturn("{}");

        assertThatThrownBy(() -> parser.parseArguments(echo, "здесь вообще нет текста"))
                .isInstanceOf(MissingArgumentsException.class)
                .hasMessageContaining("text");
    }

    @Test
    void skillWithoutParametersSkipsLlmCall() {
        Skill noArgs = new EchoSkill() {
            @Override
            public java.util.List<dev.kiselka.agent.skill.SkillParameter> parameters() {
                return java.util.List.of();
            }
        };

        assertThat(parser.parseArguments(noArgs, "любое сообщение")).isEmpty();
        Mockito.verifyNoInteractions(llm);
    }
}

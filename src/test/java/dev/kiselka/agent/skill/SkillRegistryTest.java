package dev.kiselka.agent.skill;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.kiselka.agent.llm.ChatMessage;
import dev.kiselka.agent.llm.LlmClient;
import dev.kiselka.agent.llm.LlmOptions;
import dev.kiselka.agent.skill.builtin.EchoSkill;
import dev.kiselka.agent.skill.prompt.DynamicPromptSkill;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

class SkillRegistryTest {

    private final LlmClient llm = Mockito.mock(LlmClient.class);
    private final SkillProperties props = new SkillProperties(List.of(
            new SkillProperties.PromptSkillDefinition(
                    "summarize",
                    "Кратко пересказывает длинный текст",
                    List.of(new SkillProperties.ParameterDefinition("text", "string", "Текст", true, null)),
                    "Перескажи текст:\n{text}")));

    @Test
    void combinesBeanSkillsAndYamlPromptSkills() {
        SkillRegistry registry = new SkillRegistry(List.of(new EchoSkill()), props, llm);

        assertThat(registry.all()).hasSize(2);
        assertThat(registry.byName("ECHO")).isPresent();
        assertThat(registry.byName("summarize")).isPresent();
        assertThat(registry.byName("unknown")).isEmpty();
    }

    @Test
    void routerDescriptionContainsBothSkillsAndRequiredFlags() {
        SkillRegistry registry = new SkillRegistry(
                List.of(new EchoSkill(), new dev.kiselka.agent.skill.builtin.TimeSkill()), props, llm);
        String description = registry.describeForRouter();

        assertThat(description)
                .contains("echo")
                .contains("summarize")
                .contains("time")
                .contains("ОБЯЗАТЕЛЬНЫЙ")
                .contains("необязательный");
    }

    @Test
    void dynamicPromptSkillSubstitutesArgumentsIntoTemplate() {
        when(llm.complete(anyList(), any())).thenReturn("Итог: суть текста.");
        SkillRegistry registry = new SkillRegistry(List.of(), props, llm);
        DynamicPromptSkill skill = (DynamicPromptSkill) registry.byName("summarize").orElseThrow();

        SkillResult result = skill.execute(new SkillContext(
                "test-session", "перескажи", Map.of("text", "абракадабра"),
                List.of(ChatMessage.user("перескажи"))));

        assertThat(result.text()).isEqualTo("Итог: суть текста.");
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<List<ChatMessage>> captor =
                org.mockito.ArgumentCaptor.forClass((Class<List<ChatMessage>>) (Class<?>) List.class);
        Mockito.verify(llm).complete(captor.capture(), any(LlmOptions.class));
        List<ChatMessage> sent = captor.getValue();
        assertThat(sent.get(0).content()).isEqualTo("Перескажи текст:\nабракадабра");
    }

    @Test
    void apiDescriptionExposesTypeAndSource() {
        SkillRegistry registry = new SkillRegistry(List.of(new EchoSkill()), props, llm);
        List<Map<String, Object>> api = registry.describeForApi();

        assertThat(api).extracting(v -> v.get("name")).containsExactlyInAnyOrder("echo", "summarize");
        assertThat(api).extracting(v -> v.get("type")).contains("code", "prompt");
        assertThat(api).extracting(v -> v.get("source")).contains("bean", "yaml");
    }
}

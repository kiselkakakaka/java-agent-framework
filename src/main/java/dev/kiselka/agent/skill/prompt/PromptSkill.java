package dev.kiselka.agent.skill.prompt;

import dev.kiselka.agent.llm.ChatMessage;
import dev.kiselka.agent.llm.LlmClient;
import dev.kiselka.agent.llm.LlmOptions;
import dev.kiselka.agent.skill.SkillContext;
import dev.kiselka.agent.skill.SkillResult;

import java.util.List;

/**
 * Базовый класс промпт-навыка: вся работа делается одним обращением к LLM,
 * подкласс задаёт только системный промпт.
 */
public abstract class PromptSkill implements dev.kiselka.agent.skill.Skill {

    protected final LlmClient llm;

    protected PromptSkill(LlmClient llm) {
        this.llm = llm;
    }

    @Override
    public SkillResult execute(SkillContext context) {
        String answer = llm.complete(
                List.of(
                        ChatMessage.system(buildSystemPrompt(context)),
                        ChatMessage.user(context.userMessage())),
                LlmOptions.of(0.4));
        return SkillResult.plain(answer);
    }

    /** Системный промпт навыка — обычно шаблон с подстановкой аргументов. */
    protected abstract String buildSystemPrompt(SkillContext context);
}

package dev.kiselka.agent.llm;

/**
 * Параметры конкретного вызова LLM.
 */
public record LlmOptions(double temperature) {

    public static LlmOptions of(double temperature) {
        return new LlmOptions(temperature);
    }
}

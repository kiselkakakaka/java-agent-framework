package dev.kiselka.agent.guard;

import java.util.regex.Pattern;

/**
 * Правило детерминированного сканера инъекций: regex, категория, серьёзность.
 * BLOCK — явная инъекция, блокируем сразу, без обращения к LLM.
 * SUSPICIOUS — похоже на инъекцию, но возможен ложный матч: эскалируем
 * в LLM-классификатор ({@link InjectionCatalog#LLM_CLASSIFIER_PROMPT}).
 */
public record InjectionRule(Pattern pattern, String category, Severity severity, String description) {

    public enum Severity { BLOCK, SUSPICIOUS }
}

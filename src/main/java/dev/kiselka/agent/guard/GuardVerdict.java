package dev.kiselka.agent.guard;

/**
 * Вердикт guard'а: блокировать сообщение или пропустить дальше по конвейеру.
 * source — кто вынес решение: "patterns" (детерминированный сканер)
 * или "llm" (классификатор). Попадает в трейс и в ответ пользователю.
 */
public record GuardVerdict(boolean blocked, String category, String matched, String source) {

    public static GuardVerdict allow() {
        return new GuardVerdict(false, "", "", "none");
    }

    public static GuardVerdict block(String category, String matched, String source) {
        return new GuardVerdict(true, category, matched, source);
    }
}

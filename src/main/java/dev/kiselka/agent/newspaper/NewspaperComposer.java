package dev.kiselka.agent.newspaper;

import dev.kiselka.agent.llm.ChatMessage;
import dev.kiselka.agent.llm.LlmClient;
import dev.kiselka.agent.llm.LlmException;
import dev.kiselka.agent.llm.LlmOptions;
import dev.kiselka.agent.profile.UserProfile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Редактор выпуска: собирает данные рубрик в промпт, LLM пишет газету.
 * Если LLM недоступен — выпуск всё равно выходит: сборка падает обратно
 * на текстовую вёрстку снимков (черновой режим), утро без газеты не остаётся.
 */
@Component
public class NewspaperComposer {

    private static final Logger log = LoggerFactory.getLogger(NewspaperComposer.class);

    private static final String SYSTEM_PROMPT = """
            Ты — редактор утренней газеты. На основе свежих данных рубрик напиши утренний выпуск:
            короткое живое приветствие читателя, затем по каждой рубрике блок с заголовком
            в ВЕРХНЕМ РЕГИСТРЕ и сутью в 2-4 предложениях, в конце — одна фраза-пожелание на день.
            Используй ТОЛЬКО факты из данных ниже: ничего не выдумывай, не добавляй новостей и цифр от себя.
            Если рубрика помечена «Данные не поступили» — так и напиши, что данные этой рубрики не поступили.
            Объём: 200-350 слов. Язык: русский.""";

    private final LlmClient llm;

    public NewspaperComposer(LlmClient llm) {
        this.llm = llm;
    }

    /**
     * Итог сборки: текст выпуска, HTML-версия и флаг, успела ли LLM.
     */
    public record ComposeResult(String text, String html, boolean generatedByLlm) {
    }

    public ComposeResult compose(LocalDate date, List<SectionSnapshot> snapshots) {
        return compose(date, snapshots, Optional.empty());
    }

    /**
     * Выпуск с профилем читателя: ведущий-редактор получает не только данные
     * рубрик, но и кто его читает (город, что любит/не любит) — из профиля,
     * собранного при первом запуске газеты и сохранённого в БД.
     */
    public ComposeResult compose(LocalDate date, List<SectionSnapshot> snapshots,
                                 Optional<UserProfile> profile) {
        String dataBlock = buildDataBlock(snapshots);
        String text;
        boolean byLlm;
        try {
            text = llm.complete(List.of(
                    ChatMessage.system(editorPrompt(profile)),
                    ChatMessage.user("Выпуск на " + TextLayout.formatDate(date)
                            + ".\n\nДанные рубрик:\n\n" + dataBlock)),
                    LlmOptions.of(0.7));
            byLlm = true;
            log.info("Выпуск на {} написан LLM ({} знаков)", date, text.length());
        } catch (LlmException e) {
            log.warn("LLM недоступна ({}), собираю черновой выпуск из снимков", e.getMessage());
            text = TextLayout.page("Утренняя газета", TextLayout.formatDate(date)
                    + " · черновая сборка — LLM недоступна", snapshots, TextLayout.DEFAULT_WIDTH);
            byLlm = false;
        }
        return new ComposeResult(text, buildHtml(date, text), byLlm);
    }

    /**
     * Промпт ведущего-редактора: базовые правила + персонализация. Профиль
     * читателя (город, вкусы) подмешивается только если он уже заполнен —
     * до первого запуска газета собирается по общим правилам.
     */
    String editorPrompt(Optional<UserProfile> profile) {
        String reader = profile.map(UserProfile::asPromptText).orElse("");
        if (reader.isBlank()) {
            return SYSTEM_PROMPT;
        }
        return SYSTEM_PROMPT + "\n\nЧитатель выпуска: " + reader
                + "\nПерсонализация: делай акцент на любимых темах читателя; нелюбимые темы не "
                + "включай вовсе или упоминай одной строкой без деталей. Все локальные данные "
                + "(погода, города в новостях) — по городу читателя.";
    }

    /** Данные рубрик в промпт: заголовок + тело, сбои честно помечены. */
    private String buildDataBlock(List<SectionSnapshot> snapshots) {
        List<String> blocks = new ArrayList<>();
        Locale ru = Locale.forLanguageTag("ru");
        for (SectionSnapshot snapshot : snapshots) {
            blocks.add("=== " + snapshot.title().toUpperCase(ru) + " ===");
            blocks.add(snapshot.body());
        }
        return String.join("\n\n", blocks);
    }

    private String buildHtml(LocalDate date, String text) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html lang=\"ru\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
                .append("<title>Утренняя газета · ").append(escape(date.toString())).append("</title>")
                .append("<style>")
                .append("body{font-family:Georgia,serif;max-width:720px;margin:0 auto;padding:24px;color:#1a1a1a;line-height:1.55}")
                .append("h1{letter-spacing:.08em;border-top:3px double #1a1a1a;border-bottom:3px double #1a1a1a;padding:14px 0;text-align:center;font-weight:700;margin:0 0 6px}")
                .append(".date{text-align:center;color:#555;margin-bottom:28px;font-style:italic}")
                .append("p{margin:0 0 14px}")
                .append("</style></head><body>")
                .append("<h1>УТРЕННЯЯ ГАЗЕТА</h1>")
                .append("<div class=\"date\">").append(escape(TextLayout.formatDate(date))).append("</div>");
        for (String paragraph : text.replace("\r\n", "\n").split("\n\\s*\n")) {
            sb.append("<p>").append(escape(paragraph.strip()).replace("\n", "<br>")).append("</p>");
        }
        sb.append("</body></html>");
        return sb.toString();
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}

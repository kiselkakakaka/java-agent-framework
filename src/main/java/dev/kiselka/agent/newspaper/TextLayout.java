package dev.kiselka.agent.newspaper;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Текстовая вёрстка газетной страницы: шапка, рубрики, перенос строк.
 * Всё в ASCII-разметке (=, -, *), чтобы печаталось на любом принтере
 * без сюрпризов с псевдографикой. Ширина по умолчанию — 84 символа.
 */
public final class TextLayout {

    public static final int DEFAULT_WIDTH = 84;

    private static final DateTimeFormatter DATE_HEADER =
            DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)
                    .withLocale(Locale.forLanguageTag("ru"));

    private TextLayout() {
    }

    /** Дата выпуска в шапке: «среда, 26 ноября 2026 г.». */
    public static String formatDate(LocalDate date) {
        return date.format(DATE_HEADER);
    }

    /** Полная страница: шапка + рубрики с разделителями. */
    public static String page(String title, String subtitle, List<SectionSnapshot> sections, int width) {
        StringBuilder sb = new StringBuilder();
        header(sb, title, subtitle, width);
        for (int i = 0; i < sections.size(); i++) {
            SectionSnapshot section = sections.get(i);
            if (i > 0) {
                sb.append('\n').append(divider(width)).append("\n\n");
            }
            sb.append(uppercase(section.title())).append('\n')
                    .append(dashes(section.title(), width)).append('\n')
                    .append(wrap(section.body(), width)).append('\n');
        }
        return sb.toString();
    }

    /** Документ с готовым телом (текст выпуска от LLM): шапка + обёрнутый текст + подпись. */
    public static String document(String title, String subtitle, String body, int width) {
        StringBuilder sb = new StringBuilder();
        header(sb, title, subtitle, width);
        sb.append('\n').append(wrap(body, width)).append('\n')
                .append('\n').append(divider(width)).append('\n')
                .append(center("Выпущено агентом java-agent-framework", width)).append('\n');
        return sb.toString();
    }

    private static void header(StringBuilder sb, String title, String subtitle, int width) {
        sb.append("=".repeat(width)).append('\n')
                .append(center(uppercase(title), width)).append('\n');
        if (subtitle != null && !subtitle.isBlank()) {
            sb.append(center(subtitle, width)).append('\n');
        }
        sb.append("=".repeat(width)).append('\n');
    }

    private static String uppercase(String text) {
        return text == null ? "" : text.toUpperCase(Locale.forLanguageTag("ru"));
    }

    private static String dashes(String title, int width) {
        int visible = Math.min(title == null ? 0 : title.length(), width);
        return "-".repeat(Math.max(3, visible));
    }

    private static String divider(int width) {
        return "- - ".repeat(Math.max(1, width / 4)).stripTrailing();
    }

    static String center(String text, int width) {
        String value = text == null ? "" : text;
        if (value.length() >= width) {
            return value;
        }
        int left = (width - value.length()) / 2;
        return " ".repeat(left) + value;
    }

    /** Перенос по словам; строки, длиннее ширины, жёстко режутся (URL и пр.). */
    static String wrap(String text, int width) {
        if (text == null || text.isBlank()) {
            return "";
        }
        List<String> out = new ArrayList<>();
        for (String paragraph : text.replace("\r\n", "\n").split("\n")) {
            StringBuilder line = new StringBuilder();
            for (String word : paragraph.strip().split("\\s+")) {
                if (word.isEmpty()) {
                    continue;
                }
                while (word.length() > width) { // очень длинное слово — режем
                    if (line.length() > 0) {
                        out.add(line.toString());
                        line.setLength(0);
                    }
                    out.add(word.substring(0, width));
                    word = word.substring(width);
                }
                if (line.length() == 0) {
                    line.append(word);
                } else if (line.length() + 1 + word.length() <= width) {
                    line.append(' ').append(word);
                } else {
                    out.add(line.toString());
                    line.setLength(0);
                    line.append(word);
                }
            }
            out.add(line.toString());
        }
        return String.join("\n", out);
    }
}

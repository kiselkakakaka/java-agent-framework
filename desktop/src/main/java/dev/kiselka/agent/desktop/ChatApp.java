package dev.kiselka.agent.desktop;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.themes.FlatMacDarkLaf;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.UIManager;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.UUID;

/**
 * Настольный чат агента: окно диалога с пузырями сообщений, чипами-подсказками,
 * кнопкой «Навыки» (окно «что ты умеешь») и статусом бэкенда.
 * Разговор идёт через REST API бэкенда (POST /api/chat): бэкенд может быть
 * локальным (start-agent) или удалённым (AGENT_BACKEND_URL).
 * <p>
 * Внешний вид: FlatLaf — на macOS нативная тёмная тема FlatMacDark (системные
 * шрифты, скруглённые окна, аккуратная типографика), на Windows/Linux — FlatDark.
 */
public class ChatApp {

    private static final Color BG = new Color(0x1B1C1F);
    private static final Color PANEL = new Color(0x242629);
    private static final Color BUBBLE_AGENT = new Color(0x2B2D31);
    private static final Color BUBBLE_USER = new Color(0x4E8CFF);
    private static final Color BUBBLE_ERROR = new Color(0x5C2B2E);
    private static final Color TEXT_MAIN = new Color(0xE9EAEB);
    private static final Color TEXT_MUTED = new Color(0x9AA0A8);
    private static final Color OK = new Color(0x3BA55D);
    private static final Color ERROR = new Color(0xED4245);

    /** Сообщение в истории: role = user | agent | error. */
    private record Msg(String role, String text, String meta) {
    }

    private final List<Msg> history = new ArrayList<>();
    private final ChatApi api;
    private final String sessionId;

    private JFrame frame;
    private JTextPane chatPane;
    private JTextArea input;
    private JButton sendButton;
    private JPanel chipsPanel;
    private JLabel statusLabel;
    private boolean busy = false;

    public ChatApp(ChatApi api, String sessionId) {
        this.api = api;
        this.sessionId = sessionId;
    }

    public static void main(String[] args) {
        boolean mac = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
        if (mac) {
            FlatMacDarkLaf.setup();
        } else {
            FlatDarkLaf.setup();
        }
        // Единый размер шрифта: на macOS FlatLaf берёт системный шрифт (SF Pro)
        UIManager.put("defaultFont", new Font(Font.SANS_SERIF, Font.PLAIN, 13));
        String backend = System.getenv().getOrDefault("AGENT_BACKEND_URL", "http://localhost:8080/api");
        SwingUtilities.invokeLater(() -> new ChatApp(new ChatApi(backend), loadSessionId()).show());
    }

    private void show() {
        frame = new JFrame("Kiselka Agent");
        frame.setSize(960, 680);
        frame.setMinimumSize(new Dimension(660, 480));
        frame.setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);
        frame.getContentPane().setBackground(BG);
        frame.setLayout(new BorderLayout());

        frame.add(buildHeader(), BorderLayout.NORTH);
        frame.add(buildChatArea(), BorderLayout.CENTER);
        frame.add(buildBottom(), BorderLayout.SOUTH);

        history.add(new Msg("agent",
                "Привет! Я — Kiselka Agent, локальный AI-ассистент с настроенными навыками.\n\n"
                        + "Нажми «Навыки» вверху или спроси: «что ты умеешь?» — покажу весь список.\n"
                        + "Например: «повтори: привет», «сколько времени», "
                        + "«настрой утреннюю газету» или «напечатай газету сейчас».", null));
        renderChat();
        startHealthWatch();

        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
    }

    // ── Компоненты ───────────────────────────────────────────────────────────

    private JPanel buildHeader() {
        JPanel header = new JPanel(new BorderLayout());
        header.setBackground(PANEL);
        header.setBorder(BorderFactory.createEmptyBorder(12, 16, 12, 16));

        JPanel titleBox = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        titleBox.setOpaque(false);
        JLabel title = new JLabel("Kiselka Agent");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 16f));
        title.setForeground(TEXT_MAIN);
        JLabel subtitle = new JLabel("локальный AI");
        subtitle.setFont(subtitle.getFont().deriveFont(Font.PLAIN, 12f));
        subtitle.setForeground(TEXT_MUTED);
        titleBox.add(title);
        titleBox.add(subtitle);
        header.add(titleBox, BorderLayout.WEST);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        right.setOpaque(false);
        JButton skillsButton = chipButton("Навыки");
        skillsButton.addActionListener(e -> showSkills());
        right.add(skillsButton);
        statusLabel = new JLabel("<html><font color='#9AA0A8'>●</font> подключение…</html>");
        statusLabel.setFont(statusLabel.getFont().deriveFont(Font.PLAIN, 12f));
        right.add(statusLabel);
        header.add(right, BorderLayout.EAST);
        return header;
    }

    private JScrollPane buildChatArea() {
        chatPane = new JTextPane();
        chatPane.setContentType("text/html");
        chatPane.setEditable(false);
        chatPane.setBackground(BG);
        JScrollPane scroll = new JScrollPane(chatPane);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        return scroll;
    }

    private JPanel buildBottom() {
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.setBackground(BG);
        bottom.setBorder(BorderFactory.createEmptyBorder(8, 16, 14, 16));

        chipsPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        chipsPanel.setBackground(BG);
        bottom.add(chipsPanel, BorderLayout.NORTH);

        JPanel inputRow = new JPanel(new GridBagLayout());
        inputRow.setBackground(BG);

        input = new JTextArea(3, 0);
        input.setLineWrap(true);
        input.setWrapStyleWord(true);
        input.setBackground(PANEL);
        input.setForeground(TEXT_MAIN);
        input.setCaretColor(TEXT_MAIN);
        input.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(PANEL.brighter()),
                BorderFactory.createEmptyBorder(8, 10, 8, 10)));
        input.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "send");
        input.getActionMap().put("send", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                send();
            }
        });
        // Shift+Enter (другой KeyStroke — с модификатором) сохраняет перевод строки по умолчанию

        GridBagConstraints g = new GridBagConstraints();
        g.insets = new Insets(0, 0, 0, 8);
        g.fill = GridBagConstraints.BOTH;
        g.weightx = 1.0;
        inputRow.add(new JScrollPane(input), g);

        sendButton = chipButton("Отправить");
        sendButton.setBackground(BUBBLE_USER);
        sendButton.setForeground(Color.WHITE);
        sendButton.setOpaque(true);
        sendButton.addActionListener(e -> send());
        g = new GridBagConstraints();
        g.fill = GridBagConstraints.VERTICAL;
        inputRow.add(sendButton, g);

        bottom.add(inputRow, BorderLayout.CENTER);
        return bottom;
    }

    private JButton chipButton(String text) {
        JButton button = new JButton(text);
        button.setFocusPainted(false);
        button.setBorderPainted(false);
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return button;
    }

    // ── Рендер диалога ───────────────────────────────────────────────────────

    /** Пересобирает HTML всего диалога: пузыри + мета + автоскролл вниз. */
    private void renderChat() {
        StringBuilder html = new StringBuilder();
        html.append("<html><body marginwidth=14 marginheight=12")
                .append(" style='background:#1B1C1F;")
                .append("font-family:\"Helvetica Neue\",\"Segoe UI\",sans-serif;font-size:12pt;'>");
        if (history.isEmpty()) {
            html.append("<p style='color:#9AA0A8'>Диалог пуст</p>");
        }
        for (Msg msg : history) {
            appendBubble(html, msg);
        }
        html.append("</body></html>");
        chatPane.setText(html.toString());
        chatPane.setCaretPosition(chatPane.getDocument().getLength());
    }

    private void appendBubble(StringBuilder html, Msg msg) {
        boolean user = "user".equals(msg.role);
        boolean error = "error".equals(msg.role);
        String bg = user ? "#4E8CFF" : error ? "#5C2B2E" : "#2B2D31";
        String fg = user || error ? "#FFFFFF" : "#E9EAEB";
        String align = user ? "right" : "left";
        String meta = msg.meta == null || msg.meta.isBlank() ? "" :
                "<table width='100%' cellpadding='0' cellspacing='0'>"
                        + "<tr><td height='3'></td></tr>"
                        + "<tr><td align='" + align + "'>"
                        + "<font color='#9AA0A8' size='-1'>" + escape(msg.meta) + "</font>"
                        + "</td></tr></table>";

        html.append("<table width='100%' cellpadding='0' cellspacing='0'>")
                .append("<tr><td align='").append(align).append("'>")
                // пузырь: ширина 80% от окна, отступы внутри 10px — текст не липнет к краям
                .append("<table width='80%' bgcolor='").append(bg)
                .append("' cellpadding='10' cellspacing='0'><tr><td>")
                .append("<font color='").append(fg).append("'>").append(escape(msg.text))
                .append("</font>")
                .append("</td></tr></table></td></tr>")
                .append("<tr><td height='8'></td></tr>")
                .append("</table>")
                .append(meta);
    }

    private static String escape(String text) {
        String out = text
                .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
        return out.replace("\n", "<br>");
    }

    // ── Окно «Навыки» ────────────────────────────────────────────────────────

    /**
     * Ответ на вопрос «что ты умеешь?»: список навыков берётся прямо из реестра
     * бэкенда (GET /api/skills) — то же, что агент перечисляет в чате.
     */
    private void showSkills() {
        JDialog dialog = new JDialog(frame, "Навыки агента", Dialog.ModalityType.MODELESS);
        dialog.setSize(560, 600);
        dialog.setLocationRelativeTo(frame);
        dialog.setLayout(new BorderLayout());

        JTextPane pane = new JTextPane();
        pane.setContentType("text/html");
        pane.setEditable(false);
        pane.setBackground(BG);
        pane.setText("<html><body style='background:#1B1C1F;color:#E9EAEB;"
                + "font-family:\"Helvetica Neue\",\"Segoe UI\",sans-serif;font-size:12pt;"
                + "margin:16px'><p>Загружаю навыки с бэкенда…</p></body></html>");
        JScrollPane scroll = new JScrollPane(pane);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        dialog.add(scroll, BorderLayout.CENTER);

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        footer.setBackground(PANEL);
        JButton close = chipButton("Закрыть");
        close.addActionListener(e -> dialog.dispose());
        footer.add(close);
        dialog.add(footer, BorderLayout.SOUTH);

        new SwingWorker<List<ChatApi.SkillInfo>, Void>() {
            @Override
            protected List<ChatApi.SkillInfo> doInBackground() throws Exception {
                return api.skills();
            }

            @Override
            protected void done() {
                try {
                    pane.setText(skillsHtml(get()));
                    pane.setCaretPosition(0);
                } catch (Exception e) {
                    String cause = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();
                    pane.setText("<html><body style='background:#1B1C1F;color:#E9EAEB;"
                            + "font-family:\"Helvetica Neue\",\"Segoe UI\",sans-serif;font-size:12pt;"
                            + "margin:16px'><p>Не удалось получить список навыков: " + escape(cause)
                            + "</p><p style='color:#9AA0A8'>Проверь, запущен ли бэкенд (" + startScriptName()
                            + "), и открой окно ещё раз.</p></body></html>");
                }
            }
        }.execute();

        dialog.setVisible(true);
    }

    private String skillsHtml(List<ChatApi.SkillInfo> skills) {
        StringBuilder html = new StringBuilder();
        html.append("<html><body style='background:#1B1C1F;color:#E9EAEB;")
                .append("font-family:\"Helvetica Neue\",\"Segoe UI\",sans-serif;font-size:12pt;")
                .append("margin:16px'>");
        html.append("<p><b>Вот всё, что я умею</b> <font color='#9AA0A8' size='-1'>(")
                .append(skills.size()).append(" навык").append(skills.size() == 1 ? "" : "ов")
                .append(")</font></p>");
        for (ChatApi.SkillInfo skill : skills) {
            html.append("<table width='100%' cellpadding='0' cellspacing='0'>")
                    .append("<tr><td height='8'></td></tr></table>")
                    .append("<table width='100%' bgcolor='#2B2D31' cellpadding='10' cellspacing='0'>")
                    .append("<tr><td>")
                    .append("<font color='#E9EAEB'><b>").append(escape(skill.name())).append("</b></font>")
                    .append(" <font color='#4E8CFF' size='-1'>")
                    .append("prompt".equals(skill.type()) ? "промпт-навык" : "кодовый навык").append("</font>")
                    .append("<br><font color='#E9EAEB'>").append(escape(skill.description()))
                    .append("</font>");
            if (!skill.parameters().isEmpty()) {
                html.append("<br><font color='#9AA0A8' size='-1'>параметры: ")
                        .append(escape(String.join(", ", skill.parameters()))).append("</font>");
            }
            html.append("</td></tr></table>");
        }
        html.append("<p style='color:#9AA0A8'>Попробуй прямо в чате: «что ты умеешь?», "
                + "«сколько времени», «настрой утреннюю газету».</p>");
        html.append("</body></html>");
        return html.toString();
    }

    // ── Диалог с бэкендом ────────────────────────────────────────────────────

    private void send() {
        String text = input.getText().trim();
        if (text.isEmpty() || busy) {
            return;
        }
        setBusy(true);
        history.add(new Msg("user", text, null));
        renderChat();
        input.setText("");

        new SwingWorker<ChatApi.Reply, Void>() {
            @Override
            protected ChatApi.Reply doInBackground() throws Exception {
                return api.send(sessionId, text);
            }

            @Override
            protected void done() {
                try {
                    ChatApi.Reply reply = get();
                    String meta = "навык: " + reply.skill()
                            + (reply.durationMs() > 0
                            ? " · " + String.format("%.1f", reply.durationMs() / 1000.0) + " с"
                            : "");
                    history.add(new Msg("agent", reply.answer(), meta));
                    renderChat();
                    showChips(reply.suggestions());
                } catch (Exception e) {
                    String cause = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();
                    history.add(new Msg("error", "Не удалось получить ответ: " + cause
                            + "\nПроверь, запущен ли бэкенд (" + startScriptName() + ").", null));
                    renderChat();
                    showChips(List.of());
                } finally {
                    setBusy(false);
                }
            }
        }.execute();
    }

    /** Имя скрипта запуска бэкенда под текущую ОС — для подсказок при ошибках. */
    private static String startScriptName() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("mac")) {
            return "start-agent.sh из папки KiselkaAgent";
        }
        if (os.contains("win")) {
            return "start-agent.bat";
        }
        return "start-agent.sh";
    }

    /** Чипы-подсказки: клик по чипу сразу отправляет его текст как сообщение. */
    private void showChips(List<String> suggestions) {
        chipsPanel.removeAll();
        for (String suggestion : suggestions) {
            if (suggestion == null || suggestion.isBlank()) {
                continue;
            }
            JButton chip = chipButton(suggestion);
            chip.addActionListener(e -> {
                input.setText(suggestion);
                send();
            });
            chipsPanel.add(chip);
        }
        chipsPanel.revalidate();
        chipsPanel.repaint();
    }

    private void setBusy(boolean value) {
        busy = value;
        input.setEnabled(!value);
        sendButton.setEnabled(!value);
        setStatus(value, value ? "агент думает…" : "готов");
    }

    private void setStatus(boolean ok, String text) {
        String color = ok ? "#3BA55D" : "#ED4245";
        statusLabel.setText("<html><font color='" + color + "'>●</font> " + escape(text) + "</html>");
    }

    /** Фоновый монитор бэкенда: зелёный статус, как только /api/health отвечает. */
    private void startHealthWatch() {
        Thread watcher = new Thread(() -> {
            for (int attempt = 0; attempt < 60; attempt++) {
                if (api.ping()) {
                    SwingUtilities.invokeLater(() -> setStatus(true, "бэкенд подключён"));
                    return;
                }
                if (attempt == 2) {
                    SwingUtilities.invokeLater(() -> setStatus(false,
                            "нет связи с бэкендом — запусти " + startScriptName()));
                }
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "backend-watch");
        watcher.setDaemon(true);
        watcher.start();
    }

    // ── Сессия ───────────────────────────────────────────────────────────────

    /** sessionId сохраняется в ~/.kiselka-agent: история диалога переживает перезапуск. */
    private static String loadSessionId() {
        Path file = Path.of(System.getProperty("user.home"), ".kiselka-agent", "session.properties");
        Properties props = new Properties();
        if (Files.exists(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                props.load(in);
                String stored = props.getProperty("sessionId");
                if (stored != null && !stored.isBlank()) {
                    return stored;
                }
            } catch (IOException ignored) {
                // пересоздадим ниже
            }
        }
        String created = UUID.randomUUID().toString();
        try {
            Files.createDirectories(file.getParent());
            props.setProperty("sessionId", created);
            try (OutputStream out = Files.newOutputStream(file)) {
                props.store(out, "Kiselka Agent desktop session");
            }
        } catch (IOException ignored) {
            // без сохранения тоже работаем — сессия будет только на этот запуск
        }
        return created;
    }
}

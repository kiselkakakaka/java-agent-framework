package dev.kiselka.agent.desktop;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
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
import java.util.Properties;
import java.util.UUID;

/**
 * Настольный чат агента: окно диалога с пузырями сообщений, чипами-подсказками
 * и статусом бэкенда. Разговор идёт через REST API бэкенда (POST /api/chat):
 * бэкенд может быть локальным (start-agent.bat) или удалённым (AGENT_BACKEND_URL).
 */
public class ChatApp {

    private static final Color BG = new Color(0x1E1F22);
    private static final Color PANEL = new Color(0x2B2D31);
    private static final Color BUBBLE_AGENT = new Color(0x313438);
    private static final Color BUBBLE_USER = new Color(0x4E8CFF);
    private static final Color CHIP_BG = new Color(0x3A3C41);
    private static final Color TEXT_MAIN = new Color(0xE9EAEB);
    private static final Color TEXT_MUTED = new Color(0x8A8F98);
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
        try {
            UIManager.setLookAndFeel("javax.swing.plaf.nimbus.NimbusLookAndFeel");
        } catch (Exception ignored) {
            // стандартный LAF тоже подходит
        }
        String backend = System.getenv().getOrDefault("AGENT_BACKEND_URL", "http://localhost:8080/api");
        SwingUtilities.invokeLater(() -> new ChatApp(new ChatApi(backend), loadSessionId()).show());
    }

    private void show() {
        frame = new JFrame("Kiselka Agent — локальный AI");
        frame.setSize(920, 660);
        frame.setMinimumSize(new Dimension(640, 480));
        frame.setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);
        frame.getContentPane().setBackground(BG);
        frame.setLayout(new BorderLayout());

        frame.add(buildHeader(), BorderLayout.NORTH);
        frame.add(buildChatArea(), BorderLayout.CENTER);
        frame.add(buildBottom(), BorderLayout.SOUTH);

        history.add(new Msg("agent",
                "Привет! Я агент с заранее настроенными навыками. Спроси что-нибудь — "
                        + "например: «повтори: привет» или «оформи заявку: Иванов, склад 3».", null));
        renderChat();
        startHealthWatch();

        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
    }

    // ── Компоненты ───────────────────────────────────────────────────────────

    private JPanel buildHeader() {
        JPanel header = new JPanel(new BorderLayout());
        header.setBackground(PANEL);
        header.setBorder(BorderFactory.createEmptyBorder(10, 14, 10, 14));

        JLabel title = new JLabel("💬 Kiselka Agent");
        title.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 17));
        title.setForeground(TEXT_MAIN);
        header.add(title, BorderLayout.WEST);

        statusLabel = new JLabel("<html><font color='#8A8F98'>●</font> подключение…</html>");
        statusLabel.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        header.add(statusLabel, BorderLayout.EAST);
        return header;
    }

    private JScrollPane buildChatArea() {
        chatPane = new JTextPane();
        chatPane.setContentType("text/html");
        chatPane.setEditable(false);
        chatPane.setBackground(BG);
        JScrollPane scroll = new JScrollPane(chatPane);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        return scroll;
    }

    private JPanel buildBottom() {
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.setBackground(BG);
        bottom.setBorder(BorderFactory.createEmptyBorder(8, 14, 12, 14));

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
                BorderFactory.createLineBorder(CHIP_BG), BorderFactory.createEmptyBorder(8, 10, 8, 10)));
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

        sendButton = chipButton("Отправить ➤");
        sendButton.setBackground(BUBBLE_USER);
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
        button.setBackground(CHIP_BG);
        button.setForeground(TEXT_MAIN);
        button.setFocusPainted(false);
        button.setBorderPainted(false);
        button.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return button;
    }

    // ── Рендер диалога ───────────────────────────────────────────────────────

    /** Пересобирает HTML всего диалога: пузыри + мета + автоскролл вниз. */
    private void renderChat() {
        StringBuilder html = new StringBuilder();
        html.append("<html><body style='background:#1E1F22;font-family:\"Segoe UI\",sans-serif;'>");
        if (history.isEmpty()) {
            html.append("<p style='color:#8A8F98;margin:20px'>Диалог пуст</p>");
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
        String bg = user ? "#4E8CFF" : error ? "#5C2B2E" : "#313438";
        String fg = user || error ? "#FFFFFF" : "#E9EAEB";
        String align = user ? "right" : "left";
        String meta = msg.meta == null || msg.meta.isBlank() ? "" :
                "<table width='100%' cellpadding='0' cellspacing='0'><tr><td align='" + align + "'>"
                        + "<font color='#8A8F98' size='2'>" + escape(msg.meta) + "</font>"
                        + "</td></tr></table>";

        html.append("<table width='100%' cellpadding='2' cellspacing='0'><tr>")
                .append("<td align='").append(align).append("'>")
                .append("<table width='88%' bgcolor='").append(bg).append("' cellpadding='8' cellspacing='0'><tr><td>")
                .append("<font color='").append(fg).append("'>").append(escape(msg.text)).append("</font>")
                .append("</td></tr></table></td></tr></table>")
                .append(meta);
    }

    private static String escape(String text) {
        String out = text
                .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
        return out.replace("\n", "<br>");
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
                            + "\nПроверь, запущен ли бэкенд (start-agent.bat).", null));
                    renderChat();
                    showChips(List.of());
                } finally {
                    setBusy(false);
                }
            }
        }.execute();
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
                            "нет связи с бэкендом — запусти start-agent.bat"));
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

package dev.kiselka.agent.desktop;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.themes.FlatMacDarkLaf;
import javax.imageio.ImageIO;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JFileChooser;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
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
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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

    /** Сообщение в истории: role = user | agent | error; imagePath — вложение-картинка. */
    private record Msg(String role, String text, String meta, String imagePath) {

        Msg(String role, String text, String meta) {
            this(role, text, meta, null);
        }
    }

    /** Живая карточка прогресса генерации: наполняется SSE-событиями бэкенда. */
    private static final class ProgressCard {
        String stage = "";
        String message = "";
        int percent = 0;
        long etaSec = -1;
        String previewFile = null;
        boolean active = false;
    }

    private final List<Msg> history = new ArrayList<>();
    private final ChatApi api;
    private String sessionId;
    private final ProgressCard progressCard = new ProgressCard();
    private Thread progressThread;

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
        SwingUtilities.invokeLater(() -> new ChatApp(new ChatApi(backend, loadId("profile")), loadId("session")).show());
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
        watchRuns();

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
        JButton file = chipButton("Файл");
        file.addActionListener(e -> upload());
        right.add(file);
        JButton personal = chipButton("Личное");
        JPopupMenu menu = new JPopupMenu();
        for (String command : List.of("Моя память", "Мои документы", "Мои задачи", "Результаты задач", "Личный раздел")) {
            JMenuItem item = new JMenuItem(command.equals("Личный раздел") ? "Примеры команд" : command);
            item.addActionListener(e -> {
                if (busy) return;
                String draft = input.getText();
                input.setText(command);
                send();
                input.setText(draft);
            });
            menu.add(item);
        }
        menu.addSeparator();
        JMenuItem restart = new JMenuItem("Новый диалог");
        restart.addActionListener(e -> {
            if (busy || JOptionPane.showConfirmDialog(frame,
                    "Начать новый диалог? Память, документы и задания сохранятся.",
                    "Новый диалог", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
            sessionId = newId("session");
            history.clear();
            showChips(List.of());
            renderChat();
            input.requestFocusInWindow();
        });
        menu.add(restart);
        personal.addActionListener(e -> {
            if (!busy) menu.show(personal, 0, personal.getHeight());
        });
        right.add(personal);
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

    private void upload() {
        if (busy) return;
        var chooser = new JFileChooser();
        chooser.setFileFilter(new FileNameExtensionFilter("Документы до 10 МБ",
                "pdf", "docx", "xlsx", "md", "txt", "csv"));
        if (chooser.showOpenDialog(frame) != JFileChooser.APPROVE_OPTION) return;
        Path file = chooser.getSelectedFile().toPath();
        setBusy(true);
        new SwingWorker<String, Void>() {
            protected String doInBackground() throws Exception { return api.upload(file); }
            protected void done() {
                try {
                    history.add(new Msg("agent", get(), "Документы"));
                } catch (Exception e) {
                    var cause = e.getCause() == null ? e : e.getCause();
                    history.add(new Msg("error", "Не удалось загрузить файл. " + cause.getMessage(), null));
                }
                renderChat();
                setBusy(false);
            }
        }.execute();
    }

    private void watchRuns() {
        Thread.startVirtualThread(() -> {
            var shown = new java.util.HashSet<Long>();
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    for (var run : api.runs()) {
                        if (run.path("seen").asBoolean() || !run.path("finished").isNumber()) continue;
                        long id = run.path("id").asLong();
                        if (shown.add(id)) {
                            String message = run.path("task").asText() + "\n" + run.path("result").asText();
                            SwingUtilities.invokeAndWait(() -> {
                                history.add(new Msg("agent", message, "Задача №" + run.path("jobId").asLong()));
                                renderChat();
                            });
                        }
                        api.seen(id);
                    }
                } catch (InterruptedException stopped) {
                    return;
                } catch (Exception unavailable) {
                    // Бэкенд может ещё запускаться. Повторим опрос после паузы.
                }
                try { Thread.sleep(10_000); } catch (InterruptedException stopped) { return; }
            }
        });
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
        if (progressCard.active) {
            appendProgressCard(html);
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
        String image = msg.imagePath == null ? "" :
                "<table width='100%' cellpadding='0' cellspacing='0'><tr><td height='6'></td></tr>"
                        + "<tr><td><img src='" + fileUrl(msg.imagePath) + "' width='340'></td></tr></table>";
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
                .append(image)
                .append("</td></tr></table></td></tr>")
                .append("<tr><td height='8'></td></tr>")
                .append("</table>")
                .append(meta);
    }

    /**
     * Живая карточка генерации: этап, полоса прогресса, ETA и превью картинки —
     * обновляется событиями SSE-потока /api/imagegen/stream.
     */
    private void appendProgressCard(StringBuilder html) {
        String eta = progressCard.etaSec >= 0 && "generating".equals(progressCard.stage)
                ? " · осталось ~" + progressCard.etaSec + " с"
                : progressCard.etaSec >= 0 && "download".equals(progressCard.stage)
                ? " · осталось ~" + Math.max(1, progressCard.etaSec / 60) + " мин"
                : "";
        int percent = Math.max(1, Math.min(100, progressCard.percent));
        html.append("<table width='100%' cellpadding='0' cellspacing='0'>")
                .append("<tr><td align='left'>")
                .append("<table width='80%' bgcolor='#24303C' cellpadding='10' cellspacing='0'><tr><td>")
                .append("<font color='#E9EAEB'><b>🎨 Генерация изображения</b></font><br>")
                .append("<font color='#9AA0A8' size='-1'>").append(escape(progressCard.message))
                .append(eta).append("</font>")
                .append("<table width='100%' cellpadding='1' cellspacing='0'><tr>")
                .append("<td width='").append(percent).append("%' bgcolor='#4E8CFF'><font size='-2'>&nbsp;</font></td>")
                .append("<td width='").append(100 - percent).append("%' bgcolor='#3A3D42'><font size='-2'>&nbsp;</font></td>")
                .append("</tr></table>")
                .append("<font color='#9AA0A8' size='-2'>").append(percent).append("%</font>");
        if (progressCard.previewFile != null) {
            html.append("<table width='100%' cellpadding='0' cellspacing='0'><tr><td height='8'></td></tr>")
                    .append("<tr><td><img src='").append(fileUrl(progressCard.previewFile))
                    .append("' width='320'></td></tr></table>");
        }
        html.append("</td></tr></table></td></tr>")
                .append("<tr><td height='8'></td></tr></table>");
    }

    /** file://-URL для <img> внутри JTextPane (HTMLEditorKit читает файлы с диска). */
    private static String fileUrl(String path) {
        Path normalized = Path.of(path).toAbsolutePath().normalize();
        return normalized.toUri().toString();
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
        startProgressStream();

        new SwingWorker<ChatApi.Reply, Void>() {
            @Override
            protected ChatApi.Reply doInBackground() throws Exception {
                return api.send(sessionId, text);
            }

            @Override
            protected void done() {
                stopProgressStream();
                try {
                    ChatApi.Reply reply = get();
                    String meta = "навык: " + reply.skill()
                            + (reply.durationMs() > 0
                            ? " · " + String.format("%.1f", reply.durationMs() / 1000.0) + " с"
                            : "");
                    history.add(new Msg("agent", reply.answer(), meta, attachmentImage(reply.attachments())));
                    renderChat();
                    showChips(reply.suggestions());
                } catch (Exception e) {
                    String cause = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();
                    // подсказка про запуск бэкенда — только когда он не отвечает:
                    // если бэкенд ответил ошибкой, причина уже в тексте cause
                    String hint = api.ping()
                            ? "Бэкенд запущен — причина ошибки выше."
                            : "Бэкенд не отвечает — запусти " + startScriptName() + " из папки KiselkaAgent.";
                    history.add(new Msg("error", "Не удалось получить ответ: " + cause
                            + "\n" + hint, null));
                    renderChat();
                    showChips(List.of());
                } finally {
                    setBusy(false);
                }
            }
        }.execute();
    }

    // ── Живой прогресс генерации изображений ─────────────────────────────────

    /**
     * SSE-подписка на /api/imagegen/stream: пока POST /api/chat выполняет навык,
     * бэкенд стримит события — карточка прогресса и превью картинки обновляются
     * в реальном времени. Событий нет — карточка не появляется.
     */
    private void startProgressStream() {
        progressCard.active = false;
        progressCard.previewFile = null;
        progressThread = Thread.ofVirtual().name("imagegen-progress").unstarted(() -> {
            try {
                api.streamProgress(sessionId, event -> SwingUtilities.invokeLater(() -> onProgressEvent(event)));
            } catch (Exception e) {
                // поток закрылся при завершении запроса — это штатно
            }
        });
        progressThread.start();
    }

    private void stopProgressStream() {
        if (progressThread != null) {
            progressThread.interrupt();
            progressThread = null;
        }
        progressCard.active = false;
    }

    private void onProgressEvent(Map<String, Object> event) {
        String type = String.valueOf(event.getOrDefault("type", "progress"));
        if ("preview".equals(type)) {
            Object dataUrl = event.get("dataUrl");
            if (dataUrl instanceof String url && url.startsWith("data:image")) {
                progressCard.previewFile = savePreview(url);
            }
        }
        progressCard.active = true;
        Object stage = event.get("stage");
        if (stage != null) {
            progressCard.stage = String.valueOf(stage);
        }
        Object message = event.get("message");
        if (message != null) {
            progressCard.message = String.valueOf(message);
        }
        if (event.get("percent") instanceof Number percent) {
            progressCard.percent = percent.intValue();
        }
        if (event.get("etaSec") instanceof Number eta) {
            progressCard.etaSec = eta.longValue();
        }
        renderChat();
    }

    /** data-URL превью → файл рядом с настройками чата (для <img> в карточке). */
    private static String savePreview(String dataUrl) {
        try {
            String base64 = dataUrl.substring(dataUrl.indexOf(",") + 1);
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(base64)));
            if (image == null) {
                return null;
            }
            Path file = Path.of(System.getProperty("user.home"), ".kiselka-agent", "preview-latest.jpg");
            Files.createDirectories(file.getParent());
            ImageIO.write(image, "jpg", file.toFile());
            return file.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** Первая картинка из вложений ответа: превью или сам файл. */
    private static String attachmentImage(List<Map<String, Object>> attachments) {
        if (attachments == null) {
            return null;
        }
        for (Map<String, Object> attachment : attachments) {
            for (String key : List.of("preview", "path")) {
                Object value = attachment.get(key);
                if (value instanceof String path && path.toLowerCase(Locale.ROOT)
                        .matches(".*\\.(png|jpe?g|gif)$")) {
                    return path;
                }
            }
        }
        return null;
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

    /** Пользователь подтверждает отправку подсказки после просмотра. */
    private void showChips(List<String> suggestions) {
        chipsPanel.removeAll();
        for (String suggestion : suggestions) {
            if (suggestion == null || suggestion.isBlank()) {
                continue;
            }
            JButton chip = chipButton(suggestion);
            chip.addActionListener(e -> {
                input.setText(suggestion);
                input.requestFocusInWindow();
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
    private static String loadId(String kind) {
        Path file = Path.of(System.getProperty("user.home"), ".kiselka-agent", kind + ".properties");
        Properties props = new Properties();
        if (Files.exists(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                props.load(in);
                String stored = props.getProperty(kind + "Id");
                if (stored != null && !stored.isBlank()) {
                    return stored;
                }
            } catch (IOException ignored) {
                // пересоздадим ниже
            }
        }
        return newId(kind);
    }

    private static String newId(String kind) {
        Path file = Path.of(System.getProperty("user.home"), ".kiselka-agent", kind + ".properties");
        Properties props = new Properties();
        String created = UUID.randomUUID().toString();
        try {
            Files.createDirectories(file.getParent());
            if (Files.getFileStore(file.getParent()).supportsFileAttributeView("posix")) {
                var permissions = java.nio.file.attribute.PosixFilePermissions.fromString("rw-------");
                if (Files.notExists(file)) {
                    Files.createFile(file, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(permissions));
                } else {
                    Files.setPosixFilePermissions(file, permissions);
                }
            }
            props.setProperty(kind + "Id", created);
            try (OutputStream out = Files.newOutputStream(file)) {
                props.store(out, "Kiselka Agent desktop session");
            }
        } catch (IOException ignored) {
            // без сохранения тоже работаем — сессия будет только на этот запуск
        }
        return created;
    }
}

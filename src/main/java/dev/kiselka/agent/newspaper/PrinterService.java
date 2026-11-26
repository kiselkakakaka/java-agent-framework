package dev.kiselka.agent.newspaper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.print.Doc;
import javax.print.DocFlavor;
import javax.print.DocPrintJob;
import javax.print.PrintException;
import javax.print.PrintService;
import javax.print.PrintServiceLookup;
import javax.print.SimpleDoc;
import javax.print.attribute.HashPrintRequestAttributeSet;
import javax.print.attribute.PrintRequestAttributeSet;
import javax.print.attribute.standard.Copies;
import javax.print.attribute.standard.JobName;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Печать газеты на принтер, подключённый к ПК. Три режима
 * (agent.newspaper.print-mode):
 * <ul>
 *   <li><b>jps</b> — Java Print Service: печать прямо из JVM, принтер должен
 *       поддерживать text/plain UTF-8;</li>
 *   <li><b>command</b> — внешняя команда из print-command с плейсхолдером {file}
 *       (например «lp -d Office {file}» или PowerShell-шаблон);</li>
 *   <li><b>auto</b> (по умолчанию) — сначала JPS, затем системные утилиты:
 *       lp/lpr (CUPS) на Linux/macOS, PowerShell Out-Printer на Windows.</li>
 * </ul>
 * printer-name пустой — принтер по умолчанию. В тестах ставится print-mode: off.
 */
@Component
public class PrinterService {

    private static final Logger log = LoggerFactory.getLogger(PrinterService.class);

    private final NewspaperProperties props;

    public PrinterService(NewspaperProperties props) {
        this.props = props;
    }

    /**
     * Результат печати: успех, человекочитаемый статус и имя принтера.
     */
    public record PrintOutcome(boolean success, String message, String printer) {
    }

    public PrintOutcome print(String title, String body) {
        String mode = props.printMode() == null ? "auto" : props.printMode().toLowerCase(Locale.ROOT);
        log.info("Печать газеты «{}»: режим {}", title, mode);
        return switch (mode) {
            case "off" -> new PrintOutcome(false, "Печать отключена (print-mode: off)", null);
            case "jps" -> viaJps(body);
            case "command" -> viaCommand(body);
            default -> viaAuto(body);
        };
    }

    // ---------- auto: JPS, затем системные утилиты ----------

    private PrintOutcome viaAuto(String body) {
        PrintOutcome jps = viaJps(body);
        if (jps.success()) {
            return jps;
        }
        log.info("JPS не смог ({}), пробую системные утилиты печати", jps.message());
        return viaSystemTools(body);
    }

    // ---------- Java Print Service ----------

    private PrintOutcome viaJps(String body) {
        try {
            DocFlavor flavor = DocFlavor.INPUT_STREAM.TEXT_PLAIN_UTF_8;
            PrintService[] services = PrintServiceLookup.lookupPrintServices(flavor, null);
            if (services.length == 0) {
                return new PrintOutcome(false,
                        "Java Print Service не видит принтеров с поддержкой text/plain UTF-8", null);
            }
            PrintService target = pick(services);
            Doc doc = new SimpleDoc(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)),
                    flavor, null);
            PrintRequestAttributeSet attrs = new HashPrintRequestAttributeSet();
            attrs.add(new Copies(1));
            attrs.add(new JobName("Утренняя газета", Locale.forLanguageTag("ru")));
            DocPrintJob job = target.createPrintJob();
            job.print(doc, attrs);
            return new PrintOutcome(true, "Отправлено на принтер «" + target.getName() + "» (Java Print Service)",
                    target.getName());
        } catch (PrintException e) {
            return new PrintOutcome(false, "Java Print Service: " + e.getMessage(), null);
        }
    }

    private PrintService pick(PrintService[] services) {
        String wanted = props.printerName();
        if (wanted != null && !wanted.isBlank()) {
            for (PrintService service : services) {
                if (service.getName().toLowerCase(Locale.ROOT).contains(wanted.toLowerCase(Locale.ROOT))) {
                    return service;
                }
            }
        }
        PrintService def = PrintServiceLookup.lookupDefaultPrintService();
        if (def != null) {
            for (PrintService service : services) {
                if (service.getName().equals(def.getName())) {
                    return service;
                }
            }
        }
        return services[0];
    }

    // ---------- системные утилиты ----------

    private PrintOutcome viaSystemTools(String body) {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows");
        try {
            if (windows) {
                return viaPowerShell(body);
            }
            if (commandExists("lp")) {
                return runTool("lp", body, props.printerName().isBlank()
                        ? List.of("lp")
                        : List.of("lp", "-d", props.printerName()), "lp (CUPS)");
            }
            if (commandExists("lpr")) {
                return runTool("lpr", body, props.printerName().isBlank()
                        ? List.of("lpr")
                        : List.of("lpr", "-P", props.printerName()), "lpr (CUPS)");
            }
            return new PrintOutcome(false,
                    "Не найдены lp/lpr (нужен CUPS) — задай print-command с плейсхолдером {file}", null);
        } catch (Exception e) {
            return new PrintOutcome(false, "Системная печать не удалась: " + e.getMessage(), null);
        }
    }

    private PrintOutcome viaPowerShell(String body) throws Exception {
        Path file = writeTemp(body);
        try {
            String script = props.printerName().isBlank()
                    ? "Get-Content -Raw -Encoding UTF8 '%s' | Out-Printer".formatted(file)
                    : "Get-Content -Raw -Encoding UTF8 '%s' | Out-Printer -Name '%s'"
                            .formatted(file, props.printerName());
            return runCommand(List.of("powershell", "-NoProfile", "-NonInteractive", "-Command", script),
                    "PowerShell Out-Printer", props.printerName().isBlank() ? "принтер по умолчанию" : props.printerName());
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private PrintOutcome runTool(String tool, String body, List<String> prefix, String label) throws Exception {
        Path file = writeTemp(body);
        try {
            List<String> command = new ArrayList<>(prefix);
            command.add(file.toString());
            return runCommand(command, label, props.printerName().isBlank() ? "принтер по умолчанию" : props.printerName());
        } finally {
            Files.deleteIfExists(file);
        }
    }

    // ---------- команда из конфига ----------

    private PrintOutcome viaCommand(String body) {
        String template = props.printCommand();
        if (template == null || template.isBlank() || !template.contains("{file}")) {
            return new PrintOutcome(false,
                    "print-mode: command, но print-command не задан или без плейсхолдера {file}", null);
        }
        try {
            Path file = writeTemp(body);
            try {
                String resolved = template.replace("{file}", file.toString());
                boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows");
                List<String> command = windows
                        ? List.of("cmd", "/c", resolved)
                        : List.of("sh", "-c", resolved);
                return runCommand(command, "print-command", null);
            } finally {
                Files.deleteIfExists(file);
            }
        } catch (Exception e) {
            return new PrintOutcome(false, "print-command не удалась: " + e.getMessage(), null);
        }
    }

    // ---------- запуск и файл ----------

    private PrintOutcome runCommand(List<String> command, String label, String printer) throws Exception {
        log.info("Печать через {}: {}", label, command.get(0));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        boolean finished = process.waitFor(60, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            return new PrintOutcome(false, label + " не завершилась за 60 секунд", printer);
        }
        if (process.exitValue() == 0) {
            return new PrintOutcome(true, "Напечатано через " + label
                    + (printer == null ? "" : " («" + printer + "»)"), printer);
        }
        String detail = output.strip();
        return new PrintOutcome(false, label + " вернула код " + process.exitValue()
                + (detail.isEmpty() ? "" : ": " + truncate(detail)), printer);
    }

    private boolean commandExists(String tool) {
        try {
            Process process = new ProcessBuilder("sh", "-c", "command -v " + tool)
                    .redirectErrorStream(true).start();
            boolean finished = process.waitFor(5, TimeUnit.SECONDS);
            return finished && process.getInputStream().readAllBytes().length > 0;
        } catch (Exception e) {
            return false;
        }
    }

    private Path writeTemp(String body) throws IOException {
        Path file = Files.createTempFile("newspaper-", ".txt");
        Files.writeString(file, body, StandardCharsets.UTF_8);
        file.toFile().deleteOnExit();
        return file;
    }

    private String truncate(String text) {
        return text.length() > 200 ? text.substring(0, 200) + "…" : text;
    }
}

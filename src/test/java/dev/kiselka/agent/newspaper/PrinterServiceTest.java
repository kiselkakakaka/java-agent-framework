package dev.kiselka.agent.newspaper;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Печать: режимы off / command, честные статусы без подключения реального
 * принтера. Режимы jps и auto зависят от окружения ПК — здесь проверяется
 * только аккуратный отказ, когда принтеров нет.
 */
class PrinterServiceTest {

    private NewspaperProperties props(String mode, String printerName, String command) {
        return new NewspaperProperties(true, "0 15 * * * *", "0 30 7 * * *", false,
                mode, printerName, command, "Москва", "", 5, "USD");
    }

    @Test
    void offModeSkipsPrinting() {
        PrinterService.PrintOutcome outcome = new PrinterService(props("off", "", ""))
                .print("Утренняя газета", "текст выпуска");

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.message()).contains("отключена");
    }

    @Test
    void commandTemplateRunsAndSucceeds() {
        PrinterService.PrintOutcome outcome = new PrinterService(props("command", "", "true {file}"))
                .print("Утренняя газета", "текст выпуска");

        assertThat(outcome.success()).isTrue();
        assertThat(outcome.message()).contains("print-command");
    }

    @Test
    void commandFailureReportsExitCode() {
        PrinterService.PrintOutcome outcome = new PrinterService(props("command", "", "false {file}"))
                .print("Утренняя газета", "текст выпуска");

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.message()).contains("код 1");
    }

    @Test
    void commandRequiresTemplateWithFilePlaceholder() {
        PrinterService.PrintOutcome outcome = new PrinterService(props("command", "", "lp -d Office"))
                .print("Утренняя газета", "текст выпуска");

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.message()).contains("{file}");
    }

    @Test
    void withoutPrintersRefusesHonestly() {
        // в песочнице нет ни принтеров JPS, ни lp/lpr — печать должна отказать, а не соврать
        PrinterService.PrintOutcome outcome = new PrinterService(props("auto", "", ""))
                .print("Утренняя газета", "текст выпуска");

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.message()).isNotBlank();
    }
}

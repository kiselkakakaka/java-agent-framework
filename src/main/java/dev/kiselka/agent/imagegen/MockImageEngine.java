package dev.kiselka.agent.imagegen;

import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RadialGradientPaint;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;

/**
 * Тестовый движок: рисует заглушку по шагам, повторяя протокол реального
 * sd-cli (фазы, шаги, ETA, preview.png). Нужен для CI/отладки конвейера без
 * 6 ГБ весов и для проверки чата — включается agent.imagegen.mock=true.
 */
@Component
public class MockImageEngine {

    private static final int STEPS = 6;
    private static final long STEP_MILLIS = 900;

    public record EngineResult(Path image, long wallMs, double measuredSecondsPerStep) {
    }

    public EngineResult generate(String prompt, int width, int height, Path workDir,
                                 ProgressListener progress) throws IOException, InterruptedException {
        Files.createDirectories(workDir);
        Path preview = workDir.resolve("preview.png");
        Path output = workDir.resolve("output.png");
        long started = System.currentTimeMillis();

        progress.accept(EngineInstaller.event("progress", Map.of(
                "stage", "loading", "step", 0, "steps", STEPS,
                "width", width, "height", height, "percent", 2,
                "etaSec", STEPS, "message", "[mock] Загружаю веса…")));
        Thread.sleep(400);

        for (int step = 1; step <= STEPS; step++) {
            Thread.sleep(STEP_MILLIS);
            BufferedImage image = render(prompt, width, height, step / (double) STEPS);
            ImageIO.write(image, "png", preview.toFile());
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            ImageIO.write(scale(image, 480), "jpg", bytes);
            Map<String, Object> event = EngineInstaller.event("progress", Map.of(
                    "stage", "generating", "step", step, "steps", STEPS,
                    "width", width, "height", height,
                    "percent", 3 + step * 92 / STEPS,
                    "etaSec", STEPS - step,
                    "secondsPerStep", STEP_MILLIS / 1000.0,
                    "message", "[mock] Шаг " + step + " из " + STEPS));
            event.put("type", "preview");
            event.put("dataUrl", "data:image/jpeg;base64,"
                    + Base64.getEncoder().encodeToString(bytes.toByteArray()));
            progress.accept(event);
        }

        BufferedImage finalImage = render(prompt, width, height, 1.0);
        ImageIO.write(finalImage, "png", output.toFile());
        progress.accept(EngineInstaller.event("done", Map.of(
                "stage", "done", "step", STEPS, "steps", STEPS,
                "width", width, "height", height, "percent", 100, "etaSec", 0,
                "message", "[mock] Готово")));
        return new EngineResult(output, System.currentTimeMillis() - started, STEP_MILLIS / 1000.0);
    }

    private static BufferedImage render(String prompt, int width, int height, double progress01) {
        int w = Math.min(width, 1024);
        int h = Math.min(height, 1024);
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        float radius = Math.max(w, h);
        g.setPaint(new RadialGradientPaint(
                new java.awt.geom.Point2D.Float(w * 0.35f, h * 0.35f), radius,
                new float[]{0f, 1f},
                new Color[]{
                        new Color((float) (0.15 + 0.8 * progress01),
                                (float) (0.35 + 0.3 * progress01), 0.75f),
                        new Color(0.08f, 0.10f, 0.18f)}));
        g.fillRect(0, 0, w, h);
        g.setColor(new Color(1f, 1f, 1f, 0.85f));
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.max(18, w / 32)));
        String label = "MOCK " + Math.round(progress01 * 100) + "%";
        g.drawString(label, w / 12f, h / 6f);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, Math.max(12, w / 48)));
        g.drawString(wrap(prompt, 48), w / 12f, h / 4.5f);
        g.dispose();
        return image;
    }

    private static BufferedImage scale(BufferedImage source, int maxSide) {
        double scale = Math.min(1.0, (double) maxSide / Math.max(source.getWidth(), source.getHeight()));
        BufferedImage scaled = new BufferedImage(
                Math.max(1, (int) (source.getWidth() * scale)),
                Math.max(1, (int) (source.getHeight() * scale)),
                BufferedImage.TYPE_INT_RGB);
        Graphics2D g = scaled.createGraphics();
        g.drawImage(source, 0, 0, scaled.getWidth(), scaled.getHeight(), null);
        g.dispose();
        return scaled;
    }

    private static String wrap(String text, int limit) {
        if (text == null || text.isBlank()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String word : text.split("\\s+")) {
            if (sb.length() + word.length() > limit) {
                sb.append("\n");
            }
            if (sb.length() > 200) {
                return sb.append("…").toString();
            }
            sb.append(word).append(' ');
        }
        return sb.toString();
    }
}

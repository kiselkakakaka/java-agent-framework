package dev.kiselka.agent.imagegen;

import dev.kiselka.agent.llm.ChatMessage;
import dev.kiselka.agent.llm.LlmClient;
import dev.kiselka.agent.llm.LlmOptions;
import org.apache.batik.transcoder.TranscoderInput;
import org.apache.batik.transcoder.TranscoderOutput;
import org.apache.batik.transcoder.image.PNGTranscoder;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.batik.transcoder.SVGAbstractTranscoder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.imageio.ImageIO;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Векторная ветка навыка: основная модель агента пишет SVG-код (логотипы,
 * иконки, схемы, постеры), сервис валидирует XML (с повторными попытками),
 * рендерит PNG-превью через Batik и собирает PDF через PDFBox.
 * <p>
 * Это практичный локальный подход «text → SVG» для M4 без внешних стеков:
 * референсные открытые SVG-модели (StarVector-8B и др.) тянут CUDA-окружение.
 */
@Component
public class SvgArtService {

    private static final Logger log = LoggerFactory.getLogger(SvgArtService.class);

    private static final String SYSTEM_PROMPT = """
            Ты — художник-векторист. Напиши ЕДИНСТВЕННЫЙ SVG-документ по идее пользователя.

            Жёсткие правила:
            - Только SVG 1.1: корневой тег <svg xmlns="http://www.w3.org/2000/svg" width="..." height="..." viewBox="...">.
            - Разрешены: rect, circle, ellipse, path, polygon, polyline, line, g, defs,
              linearGradient, radialGradient, text, tspan, use, clipPath, атрибут transform.
            - Запрещены: внешние ссылки, <image>, <script>, @font-face, CSS-классы, rgba() —
              цвет задавай fill="#rrggbb" и fill-opacity="0..1".
            - Размер по смыслу: иконка/логотип — 512x512, постер/открытка — 1200x630, схема — 1000x700.
            - Качество: выстроенная композиция, градиенты, мягкие тени через fill-opacity,
              аккуратные кривые. Текст только если пользователь просил.
            Верни ТОЛЬКО SVG-код: без markdown, без ```-ограждений, без пояснений.""";

    private final LlmClient llm;
    private final ImageGenProperties props;

    public SvgArtService(LlmClient llm, ImageGenProperties props) {
        this.llm = llm;
        this.props = props;
    }

    public record SvgArtResult(Path svg, Path previewPng, Path pdf, int attempts) {
    }

    /**
     * Генерация вектора: LLM-код → проверка XML → (при ошибке повтор с обратной
     * связью) → PNG-превью (Batik) → PDF (PDFBox). Все три файла кладутся рядом.
     */
    public SvgArtResult generate(String subject, String style, Path workDir,
                                 ProgressListener progress) throws IOException, InterruptedException {
        Files.createDirectories(workDir);
        Path svgFile = workDir.resolve("art.svg");
        String userText = subject + (style == null || style.isBlank()
                ? ""
                : "\nСтиль: " + style);

        int attempts = 0;
        String feedback = "";
        while (attempts < props.maxSvgAttempts()) {
            attempts++;
            progress.accept(EngineInstaller.event("stage", Map.of(
                    "stage", "svg",
                    "attempt", attempts,
                    "message", attempts == 1
                            ? "Основная модель рисует вектор…"
                            : "Правлю вектор (попытка " + attempts + ")…")));

            List<ChatMessage> messages = new java.util.ArrayList<>();
            messages.add(ChatMessage.system(SYSTEM_PROMPT));
            messages.add(ChatMessage.user(userText));
            if (!feedback.isEmpty()) {
                messages.add(ChatMessage.user("Предыдущий ответ не прошёл проверку: " + feedback
                        + "\nИсправь и верни полный корректный SVG."));
            }
            String raw = llm.complete(messages, LlmOptions.of(0.4));

            String svg = extractSvg(raw);
            String error = validate(svg);
            if (error != null) {
                log.info("SVG-попытка {} отбита: {}", attempts, error);
                feedback = error;
                continue;
            }
            Files.writeString(svgFile, svg, StandardCharsets.UTF_8);
            Path preview = renderPreview(svgFile, workDir.resolve("art-preview.png"));
            Path pdf = buildPdf(preview, workDir.resolve("art.pdf"));
            log.info("SVG готов за {} попыток: {}", attempts, svgFile);
            return new SvgArtResult(svgFile, preview, pdf, attempts);
        }
        throw new IOException("Основная модель за " + props.maxSvgAttempts()
                + " попыток не выдала корректный SVG — попробуй переформулировать");
    }

    // ── Разбор и валидация ───────────────────────────────────────────────────

    /** Достаёт SVG из ответа модели (с ограждениями ```svg или без них). */
    static String extractSvg(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.replaceAll("```+(svg|xml)?", "").strip();
        int start = text.indexOf("<svg");
        int end = text.lastIndexOf("</svg>");
        if (start < 0 || end < 0 || end <= start) {
            return text;
        }
        return text.substring(start, end + "</svg>".length()).strip();
    }

    /** null — SVG корректен; иначе человекочитаемая причина отбоя. */
    static String validate(String svg) {
        if (svg == null || svg.isBlank() || !svg.contains("<svg")) {
            return "нет SVG-документа в ответе";
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            // XXE-защита: внешние сущности SVG не нужны
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            Document document = factory.newDocumentBuilder()
                    .parse(new ByteArrayInputStream(svg.getBytes(StandardCharsets.UTF_8)));
            Element root = document.getDocumentElement();
            if (!"svg".equals(root.getTagName())) {
                return "корневой тег — не <svg>";
            }
            if (!root.hasAttribute("viewBox") && (!root.hasAttribute("width") || !root.hasAttribute("height"))) {
                return "не задан viewBox или width/height";
            }
            return null;
        } catch (Exception e) {
            return "XML не разбирается: " + e.getMessage();
        }
    }

    // ── Рендер и PDF ─────────────────────────────────────────────────────────

    private static Path renderPreview(Path svgFile, Path pngFile) throws IOException {
        PNGTranscoder transcoder = new PNGTranscoder();
        transcoder.addTranscodingHint(SVGAbstractTranscoder.KEY_WIDTH, 900f);
        try (OutputStream out = Files.newOutputStream(pngFile)) {
            try {
                transcoder.transcode(new TranscoderInput(svgFile.toUri().toString()),
                        new TranscoderOutput(out));
            } catch (org.apache.batik.transcoder.TranscoderException e) {
                throw new IOException("Batik не смог отрисовать SVG: " + e.getMessage(), e);
            }
        }
        return pngFile;
    }

    private static Path buildPdf(Path previewPng, Path pdfFile) throws IOException {
        BufferedImage image = ImageIO.read(previewPng.toFile());
        if (image == null) {
            throw new IOException("Превью SVG не отрисовалось для PDF");
        }
        try (PDDocument document = new PDDocument()) {
            // страница = размер картинки при 96 DPI (px → pt = *0.75)
            PDRectangle size = new PDRectangle(image.getWidth() * 0.75f, image.getHeight() * 0.75f);
            PDPage page = new PDPage(size);
            document.addPage(page);
            PDImageXObject pdImage = LosslessFactory.createFromImage(document, image);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.drawImage(pdImage, 0, 0, size.getWidth(), size.getHeight());
            }
            document.save(pdfFile.toFile());
        }
        return pdfFile;
    }
}

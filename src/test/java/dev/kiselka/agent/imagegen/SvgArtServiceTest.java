package dev.kiselka.agent.imagegen;

import org.apache.batik.util.ParsedURL;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;

import dev.kiselka.agent.llm.ChatMessage;
import dev.kiselka.agent.llm.LlmClient;
import dev.kiselka.agent.llm.LlmOptions;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Векторная ветка навыка: LLM возвращает SVG-код → сервис валидирует, рендерит
 * PNG-превью (Batik) и собирает PDF (PDFBox). Проверяем весь конвейер на фейковой
 * LLM — без сети и без весов.
 */
class SvgArtServiceTest {

    private static final String GOOD_SVG = """
            <svg xmlns="http://www.w3.org/2000/svg" width="512" height="512" viewBox="0 0 512 512">
              <defs>
                <linearGradient id="g" x1="0" y1="0" x2="1" y2="1">
                  <stop offset="0" stop-color="#4E8CFF"/>
                  <stop offset="1" stop-color="#2B2D31"/>
                </linearGradient>
              </defs>
              <rect width="512" height="512" rx="64" fill="url(#g)"/>
              <circle cx="256" cy="220" r="110" fill="#FFD866" fill-opacity="0.9"/>
              <text x="256" y="420" font-family="sans-serif" font-size="42" fill="#FFFFFF"
                    text-anchor="middle">Kiselka</text>
            </svg>
            """;

    @TempDir
    Path tempDir;

    @Test
    void extractSvgCutsFencesAndNoise() {
        String raw = "Вот ваш логотип:\n```svg\n" + GOOD_SVG + "\n```\nПользуйтесь!";
        assertEquals(GOOD_SVG.strip(), SvgArtService.extractSvg(raw).strip());
    }

    @Test
    void validateAcceptsGoodSvgAndRejectsBroken() throws Exception {
        assertNotNull(SafeSvg.parse(GOOD_SVG));
        assertThrows(IOException.class, () -> SafeSvg.parse("<svg xmlns='http://www.w3.org/2000/svg'><rect"));
        assertThrows(IOException.class, () -> SafeSvg.parse("просто текст без svg"));
        assertThrows(IOException.class, () -> SafeSvg.parse(
                "<!DOCTYPE svg [<!ENTITY example SYSTEM 'file:///not-used'>]>" + GOOD_SVG));
        assertThrows(IOException.class, () -> SafeSvg.parse(
                "<?xml-stylesheet href='external.css'?>" + GOOD_SVG));
        assertThrows(IOException.class, () -> SafeSvg.parse(GOOD_SVG.replace("www.w3.org", "example.org")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "<script/>", "<foreignObject/>", "<animate/>", "<style/>",
            "<g onload='test'/>", "<g xml:base='https://example.invalid/'/>",
            "<image href='file:///not-used'/>", "<use href='outside.svg#shape'/>",
            "<linearGradient xmlns:xlink='http://www.w3.org/1999/xlink' xlink:href='outside.svg#g'/>",
            "<rect style='fill:red'/>", "<rect fill='url(https://example.invalid/paint)'/>",
            "<rect stroke='url(data:,test)'/>", "<rect clip-path='URL(file:///not-used)'/>",
            "<rect fill='u&#114;l(external.svg#gradient)'/>", "<rect fill='u\\72l(other.svg#id)'/>",
            "<g xmlns='http://example.invalid'/>", "<?xml-stylesheet href='file:///not-used'?>",
            "<xi:include xmlns:xi='http://www.w3.org/2001/XInclude' href='other.xml'/>"
    })
    void rejectsActiveContentAndNonLocalReferences(String element) {
        String svg = GOOD_SVG.replace("</svg>", element + "</svg>");
        assertThrows(IOException.class, () -> SafeSvg.parse(svg));
    }

    @Test
    void rendererIndependentlyDeniesScriptsAndResources() {
        var agent = new SvgArtService.StaticPngTranscoder().createUserAgent();
        var doc = new ParsedURL("https://example.invalid/image.svg");
        var sameOrigin = new ParsedURL("https://example.invalid/other.svg");
        assertThrows(SecurityException.class, () -> agent.checkLoadExternalResource(sameOrigin, doc));
        assertThrows(SecurityException.class, () -> agent.checkLoadExternalResource(new ParsedURL("file:///not-used"), doc));
        assertThrows(SecurityException.class, () -> agent.checkLoadScript("text/javascript", sameOrigin, doc));
    }

    @Test
    void rejectedDocumentIsNeverSavedOrRendered() {
        var service = new SvgArtService((messages, options) -> "<!DOCTYPE svg>" + GOOD_SVG,
                new ImageGenProperties(true, "", "", false, 2, 45, 15, 1));
        assertThrows(IOException.class, () -> service.generate("иконка", "", tempDir, event -> {}));
        assertFalse(Files.exists(tempDir.resolve("art.svg")));
        assertFalse(Files.exists(tempDir.resolve("art-preview.png")));
        assertFalse(Files.exists(tempDir.resolve("art.pdf")));
    }

    @Test
    void fullPipelineProducesSvgPreviewAndPdf() throws Exception {
        LlmClient fixedLlm = (messages, options) -> "```svg\n" + GOOD_SVG + "\n```";
        SvgArtService service = new SvgArtService(fixedLlm,
                new ImageGenProperties(true, tempDir.toString(), tempDir.resolve("models").toString(),
                        false, 2, 45, 15, 3));

        SvgArtService.SvgArtResult result = service.generate("логотип Kiselka", "минимализм",
                tempDir.resolve("work"), event -> {
                });

        assertTrue(Files.isRegularFile(result.svg()), "SVG-файл должен существовать");
        assertTrue(Files.isRegularFile(result.previewPng()), "PNG-превью должно существовать");
        assertTrue(Files.isRegularFile(result.pdf()), "PDF должен существовать");
        assertTrue(Files.size(result.previewPng()) > 5_000, "превью не должно быть пустым");
        assertTrue(Files.size(result.pdf()) > 5_000, "PDF не должен быть пустым");
        assertEquals(1, result.attempts(), "корректный SVG принимается с первой попытки");

        // PDF открывается как валидный документ
        try (var document = org.apache.pdfbox.Loader.loadPDF(result.pdf().toFile())) {
            assertEquals(1, document.getPages().getCount());
        }
    }

    @Test
    void brokenSvgIsRetriedWithFeedback() throws Exception {
        // первая попытка — мусор, вторая — корректный SVG
        LlmClient flakyLlm = new LlmClient() {
            int calls = 0;

            @Override
            public String complete(List<ChatMessage> messages, LlmOptions options) {
                calls++;
                return calls == 1 ? "извините, вот набросок <svg" : GOOD_SVG;
            }
        };
        SvgArtService service = new SvgArtService(flakyLlm,
                new ImageGenProperties(true, tempDir.toString(), tempDir.resolve("models").toString(),
                        false, 2, 45, 15, 3));

        SvgArtService.SvgArtResult result = service.generate("иконка", "",
                tempDir.resolve("work"), event -> {
                });
        assertEquals(2, result.attempts(), "после битого XML должна быть вторая попытка");
        assertTrue(Files.isRegularFile(result.svg()));
    }
}

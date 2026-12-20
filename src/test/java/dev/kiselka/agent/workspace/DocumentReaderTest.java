package dev.kiselka.agent.workspace;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.*;

class DocumentReaderTest {
    @Test
    void keepsPageNumbersAndPdfText() throws Exception {
        try (var pdf = new PDDocument(); var bytes = new ByteArrayOutputStream()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (String line : new String[]{"First", "Second"}) {
                var page = new PDPage();
                pdf.addPage(page);
                try (var content = new PDPageContentStream(pdf, page)) {
                    content.beginText();
                    content.setFont(font, 12);
                    content.newLineAtOffset(25, 100);
                    content.showText(line);
                    content.endText();
                }
            }
            pdf.save(bytes);
            assertThat(DocumentReader.read("demo.pdf", bytes.toByteArray())).containsExactly(
                    new DocumentReader.Part("стр. 1", "First"), new DocumentReader.Part("стр. 2", "Second"));
        }
    }

    @Test
    void extractsWordAndSpreadsheetWithoutEvaluatingFormulas() throws Exception {
        var doc = zip(Map.of("word/document.xml",
                "<w:document xmlns:w='urn:test'><w:p><w:r><w:t>Договор</w:t></w:r></w:p></w:document>"));
        assertThat(DocumentReader.read("one.DOCX", doc).getFirst().text()).isEqualTo("Договор");
        var xls = zip(Map.of("xl/sharedStrings.xml", "<sst><si><t>Итого</t></si></sst>",
                "xl/worksheets/sheet2.xml", "<sheet><row><c t='s'><v>0</v></c>"
                        + "<c><f>2+3</f><v>5</v></c><c t='inlineStr'><is><t>руб.</t></is></c></row></sheet>"));
        assertThat(DocumentReader.read("two.xlsx", xls).getFirst())
                .isEqualTo(new DocumentReader.Part("лист 2", "Итого\t5\tруб."));
    }

    @Test
    void rejectsUnsupportedFilesInvalidUtf8EmptyTextAndDtd() throws Exception {
        var xml = zip(Map.of("word/document.xml", "<!DOCTYPE a><a><t>test</t></a>"));
        assertThatIllegalArgumentException().isThrownBy(() -> DocumentReader.read("a.docx", xml));
        assertThatIllegalArgumentException().isThrownBy(() -> DocumentReader.read("a.bin", xml));
        assertThatIllegalArgumentException().isThrownBy(() -> DocumentReader.read("a.txt", new byte[]{-1}));
        assertThatIllegalArgumentException().isThrownBy(() -> DocumentReader.read("a.txt", " ".getBytes(UTF_8)));
        assertThatIllegalArgumentException().isThrownBy(() -> DocumentReader.read("a.md", new byte[10_485_761]));
    }

    private byte[] zip(Map<String, String> files) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var stream = new ZipOutputStream(bytes)) {
            for (var entry : files.entrySet()) {
                stream.putNextEntry(new ZipEntry(entry.getKey()));
                stream.write(entry.getValue().getBytes(UTF_8));
                stream.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}

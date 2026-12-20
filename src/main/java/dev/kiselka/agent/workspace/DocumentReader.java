package dev.kiselka.agent.workspace;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipInputStream;

/** Локальное чтение текста без распаковки файлов на диск и без выполнения формул и макросов. */
final class DocumentReader {
    static final int MAX_BYTES = 10 * 1024 * 1024;
    private static final int MAX_TEXT = 400_000;
    private final List<Part> parts = new ArrayList<>();
    private int total;

    record Part(String location, String text) {}

    static List<Part> read(String name, byte[] bytes) {
        if (bytes.length == 0 || bytes.length > MAX_BYTES) throw new IllegalArgumentException("Нужен файл до 10 МБ");
        var reader = new DocumentReader();
        try {
            switch (name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)) {
                case "pdf" -> reader.pdf(bytes);
                case "docx" -> reader.office(bytes, false);
                case "xlsx" -> reader.office(bytes, true);
                case "md", "txt", "csv" -> reader.add("текст",
                        StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
                default -> throw new IllegalArgumentException("Поддерживаются PDF, DOCX, XLSX, TXT, MD, CSV");
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (IOException | XMLStreamException | RuntimeException e) {
            throw new IllegalArgumentException("Не удалось прочитать файл. Проверьте формат, кодировку UTF-8 и защиту паролем.");
        }
        if (reader.parts.isEmpty()) throw new IllegalArgumentException("Нет текста для поиска. Для сканов требуется OCR.");
        return reader.parts;
    }

    private void add(String location, String raw) {
        String text = raw.replace("\uFEFF", "").strip();
        if (text.indexOf(0) >= 0) throw new IllegalArgumentException("Файл содержит двоичные данные");
        total += text.length();
        if (total > MAX_TEXT) throw new IllegalArgumentException("Слишком много текста. Максимум 400 000 символов.");
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + 1100, text.length());
            if (end < text.length()) {
                int boundary = Math.max(text.lastIndexOf('\n', end), text.lastIndexOf(' ', end));
                if (boundary > start + 650) end = boundary;
                if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
            }
            parts.add(new Part(location, text.substring(start, end)));
            if (end == text.length()) break;
            start = end - 80;
            if (Character.isLowSurrogate(text.charAt(start))) start++;
        }
    }

    private void pdf(byte[] bytes) throws IOException {
        try (var pdf = Loader.loadPDF(bytes)) {
            if (pdf.isEncrypted() || pdf.getNumberOfPages() > 200) {
                throw new IllegalArgumentException("Нужен PDF без шифрования, до 200 страниц");
            }
            var buffer = new StringWriter();
            new PDFTextStripper() {
                @Override
                protected void endPage(PDPage page) throws IOException {
                    super.endPage(page);
                    add("стр. " + getCurrentPageNo(), buffer.toString());
                    buffer.getBuffer().setLength(0);
                }
            }.writeText(pdf, buffer);
        }
    }

    private void office(byte[] bytes, boolean excel) throws IOException, XMLStreamException {
        Map<String, byte[]> xml = new TreeMap<>();
        int remaining = 20 * 1024 * 1024;
        int entries = 0;
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (++entries > 1000) throw new IOException("Слишком много элементов");
                byte[] contents = zip.readNBytes(remaining + 1);
                remaining -= contents.length;
                if (remaining < 0) throw new IOException("Превышен размер распакованного архива");
                String path = entry.getName();
                if (path.equals("word/document.xml") || path.equals("xl/sharedStrings.xml")
                        || path.matches("xl/worksheets/sheet[0-9]{1,5}\\.xml")) {
                    if (xml.put(path, contents) != null) throw new IOException("Повторяющийся элемент");
                }
            }
        }
        if (!excel) {
            if (!xml.containsKey("word/document.xml")) throw new IOException("Нет документа Word");
            add("Word", parseXml(xml.get("word/document.xml"), "word", List.of()));
            return;
        }
        List<String> strings = new ArrayList<>();
        if (xml.containsKey("xl/sharedStrings.xml")) parseXml(xml.get("xl/sharedStrings.xml"), "strings", strings);
        for (var item : xml.entrySet()) {
            if (item.getKey().startsWith("xl/worksheets/")) {
                add("лист " + item.getKey().replaceAll("\\D", ""), parseXml(item.getValue(), "sheet", strings));
            }
        }
    }

    private static String parseXml(byte[] bytes, String mode, List<String> shared) throws XMLStreamException, IOException {
        XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setXMLResolver((a, b, c, d) -> { throw new XMLStreamException("Внешние ресурсы запрещены"); });
        var xml = factory.createXMLStreamReader(new ByteArrayInputStream(bytes));
        var out = new StringBuilder();
        boolean sharedIndex = false;
        int depth = 0;
        try {
            while (xml.hasNext()) {
                int event = xml.next();
                if (event == XMLStreamConstants.DTD || event == XMLStreamConstants.ENTITY_REFERENCE) {
                    throw new XMLStreamException("DTD запрещён");
                }
                if (event == XMLStreamConstants.START_ELEMENT) {
                    if (++depth > 100) throw new IOException();
                    String tag = xml.getLocalName();
                    if (mode.equals("sheet") && tag.equals("c")) sharedIndex = "s".equals(xml.getAttributeValue(null, "t"));
                    if (tag.equals("t") || (mode.equals("sheet") && tag.equals("v"))) {
                        String value = xml.getElementText();
                        depth--;
                        if (tag.equals("v") && sharedIndex) value = shared.get(Integer.parseInt(value.strip()));
                        out.append(value);
                    }
                } else if (event == XMLStreamConstants.END_ELEMENT) {
                    depth--;
                    switch (xml.getLocalName()) {
                        case "p", "br", "row" -> out.append('\n');
                        case "tab", "c" -> out.append('\t');
                        case "si" -> {
                            if (mode.equals("strings")) {
                                if (shared.size() >= 100_000) throw new IOException();
                                shared.add(out.toString());
                                out.setLength(0);
                            }
                        }
                    }
                }
                if (out.length() > MAX_TEXT) throw new IOException();
            }
            return out.toString();
        } finally {
            xml.close();
        }
    }
}

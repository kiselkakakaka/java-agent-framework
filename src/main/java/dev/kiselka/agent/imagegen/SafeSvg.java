package dev.kiselka.agent.imagegen;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.StringReader;
import java.util.Set;
import java.util.regex.Pattern;

/** Статическое подмножество SVG, пригодное и для Batik, и для выдачи исходника браузеру. */
final class SafeSvg {
    private static final String SVG = "http://www.w3.org/2000/svg";
    private static final String XLINK = "http://www.w3.org/1999/xlink";
    private static final Set<String> ELEMENTS = Set.of(
            "rect", "circle", "ellipse", "path", "polygon", "polyline", "line", "g", "defs",
            "linearGradient", "radialGradient", "stop", "text", "tspan", "clipPath", "title", "desc");
    private static final Set<String> ATTRIBUTES = Set.of(
            "id", "version", "viewBox", "width", "height", "preserveAspectRatio",
            "x", "y", "x1", "x2", "y1", "y2", "cx", "cy", "rx", "ry", "r", "fx", "fy",
            "dx", "dy", "d", "points", "transform", "opacity", "fill", "fill-opacity", "fill-rule",
            "stroke", "stroke-width", "stroke-opacity", "stroke-linecap", "stroke-linejoin",
            "stroke-miterlimit", "stroke-dasharray", "stroke-dashoffset", "clip-path", "clip-rule",
            "clipPathUnits", "gradientUnits", "gradientTransform", "spreadMethod", "offset",
            "stop-color", "stop-opacity", "color", "font-family", "font-size", "font-style",
            "font-weight", "text-anchor", "dominant-baseline", "alignment-baseline",
            "letter-spacing", "word-spacing", "textLength", "lengthAdjust", "rotate");
    private static final Pattern LOCAL_URL = Pattern.compile("url\\(#[A-Za-z_][A-Za-z0-9_.-]*\\)");
    private static final Pattern COLOR = Pattern.compile("#[a-fA-F0-9]{3,8}|[a-zA-Z]+|rgb\\([0-9.,% ]+\\)");

    private SafeSvg() {}

    static Document parse(String svg) throws IOException {
        if (svg == null || svg.isBlank() || svg.length() > 1_000_000) {
            throw new IOException("Ожидается непустой SVG размером до миллиона символов");
        }
        try {
            var factory = DocumentBuilderFactory.newDefaultNSInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setAttribute("jdk.xml.maxElementDepth", 64);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            builder.setEntityResolver((publicId, systemId) -> {
                throw new SAXException("Внешние сущности запрещены");
            });
            Document document = builder.parse(new InputSource(new StringReader(svg)));
            Element root = document.getDocumentElement();
            if (!"svg".equals(root.getTagName()) || !SVG.equals(root.getNamespaceURI())) {
                throw new IOException("Нужен корневой элемент svg с xmlns=\"" + SVG + "\"");
            }
            if (!root.hasAttribute("viewBox") && !(root.hasAttribute("width") && root.hasAttribute("height"))) {
                throw new IOException("Не задан viewBox или width/height");
            }
            checkChildren(document, root);
            return document;
        } catch (ParserConfigurationException | SAXException e) {
            throw new IOException("Нужен корректный XML без DTD и внешних сущностей", e);
        }
    }

    private static void checkChildren(Node parent, Element root) throws IOException {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            switch (node.getNodeType()) {
                case Node.ELEMENT_NODE -> {
                    if (!SVG.equals(node.getNamespaceURI()) || (node != root && !ELEMENTS.contains(node.getNodeName()))) {
                        throw new IOException("Используй только статические фигуры, текст и градиенты SVG");
                    }
                    var attributes = node.getAttributes();
                    for (int i = 0; i < attributes.getLength(); i++) {
                        checkAttribute(attributes.item(i));
                    }
                    checkChildren(node, root);
                }
                case Node.TEXT_NODE, Node.COMMENT_NODE, Node.CDATA_SECTION_NODE -> { }
                default -> throw new IOException("Служебные инструкции XML запрещены");
            }
        }
    }

    private static void checkAttribute(Node attr) throws IOException {
        String name = attr.getNodeName();
        String value = attr.getNodeValue().strip();
        if (("xmlns".equals(name) && SVG.equals(value)) || ("xmlns:xlink".equals(name) && XLINK.equals(value))) {
            return;
        }
        // Никаких href, xml:base, обработчиков событий, произвольных стилей и CSS-экранирования.
        if (attr.getNamespaceURI() != null || !ATTRIBUTES.contains(name)
                || value.contains("\\") || value.contains("/*") || value.contains("@")) {
            throw new IOException("Используй только разрешённые атрибуты SVG без CSS и ссылок");
        }
        boolean safe = switch (name) {
            case "fill", "stroke" -> COLOR.matcher(value).matches() || LOCAL_URL.matcher(value).matches();
            case "color", "stop-color" -> COLOR.matcher(value).matches();
            case "clip-path" -> value.equals("none") || LOCAL_URL.matcher(value).matches();
            default -> !value.toLowerCase(java.util.Locale.ROOT).contains("url(");
        };
        if (!safe) {
            throw new IOException("Разрешены только цвета и локальные ссылки вида url(#id)");
        }
    }
}

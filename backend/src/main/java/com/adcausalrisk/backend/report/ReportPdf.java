package com.adcausalrisk.backend.report;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Typesets authorized text only. Layout and page furniture are independent of the UI. */
public final class ReportPdf {
    private static final float LEFT = 48;
    private static final float RIGHT = PDRectangle.A4.getWidth() - LEFT;
    private static final Color INK = new Color(28, 48, 60);
    private static final Color TEAL = new Color(16, 84, 91);
    private record Line(String value, int size, float height, boolean heading) {}

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuu/MM/dd HH:mm:ss 'UTC+8'")
            .withZone(ZoneId.of("Asia/Shanghai"));

    public static String timestamp(Object value) {
        if (value == null) return "—";
        try {
            return TIME.format(Instant.parse(value.toString()));
        } catch (DateTimeParseException unzoned) {
            return value.toString();
        }
    }

    private final String title;
    private final String identifier;
    private final List<Line> blocks = new ArrayList<>();

    public ReportPdf(String title, String identifier) {
        this.title = title;
        this.identifier = identifier;
    }

    public ReportPdf section(String value) {
        blocks.add(new Line(value, 14, 33, true));
        return this;
    }

    public ReportPdf text(String value) {
        blocks.add(new Line(value, 11, 18, false));
        return this;
    }

    public byte[] render() throws IOException {
        try (var document = new PDDocument();
             var source = ReportPdf.class.getResourceAsStream("/fonts/ReportSans.ttf");
             var bytes = new ByteArrayOutputStream()) {
            if (source == null) throw new IOException("Missing bundled report font");
            var font = PDType0Font.load(document, source, true);
            var lines = new ArrayList<Line>();
            for (Line block : blocks) {
                for (String paragraph : block.value().split("\\R")) {
                    if (!paragraph.isBlank()) wrap(font, block, paragraph, lines);
                }
            }
            int offset = 0;
            do {
                var page = new PDPage(PDRectangle.A4);
                document.addPage(page);
                try (var stream = new PDPageContentStream(document, page)) {
                    draw(stream, font, 10, LEFT, 793, "AD-CausalRisk     /     " + identifier, TEAL);
                    draw(stream, font, 19, LEFT, 759, title, INK);
                    rule(stream, 745);
                    float y = 737;
                    while (offset < lines.size()) {
                        Line line = lines.get(offset);
                        if (y - line.height() - (line.heading() ? 18 : 0) < 76) break;
                        y -= line.height();
                        draw(stream, font, line.size(), LEFT, y, line.value(), line.heading() ? TEAL : INK);
                        offset++;
                    }
                    rule(stream, 59);
                    draw(stream, font, 9, LEFT, 40, "研究参考  /  不用于诊疗决策", INK);
                    draw(stream, font, 9, RIGHT - 66, 40, "第 " + document.getNumberOfPages() + " 页", INK);
                }
            } while (offset < lines.size());
            document.save(bytes);
            return bytes.toByteArray();
        }
    }

    private static void wrap(PDType0Font font, Line block, String text, List<Line> lines) throws IOException {
        var row = new StringBuilder();
        float width = 0;
        for (int cp : text.codePoints().toArray()) {
            String glyph = new String(Character.toChars(cp));
            float advance;
            try {
                advance = font.getStringWidth(glyph);
            } catch (IllegalArgumentException unsupported) {
                glyph = "[U+" + Integer.toHexString(cp).toUpperCase(Locale.ROOT) + "]";
                advance = font.getStringWidth(glyph);
            }
            advance *= block.size() / 1000f;
            if (width + advance > RIGHT - LEFT) {
                lines.add(new Line(row.toString(), block.size(), block.height(), block.heading()));
                row.setLength(0);
                width = 0;
            }
            row.append(glyph);
            width += advance;
        }
        lines.add(new Line(row.toString(), block.size(), block.height(), block.heading()));
    }

    private static void draw(PDPageContentStream stream, PDType0Font font, int size,
                             float x, float y, String text, Color color) throws IOException {
        stream.beginText();
        stream.setNonStrokingColor(color);
        stream.setFont(font, size);
        stream.newLineAtOffset(x, y);
        stream.showText(text);
        stream.endText();
    }

    private static void rule(PDPageContentStream stream, float y) throws IOException {
        stream.setStrokingColor(TEAL);
        stream.moveTo(LEFT, y);
        stream.lineTo(RIGHT, y);
        stream.stroke();
    }
}

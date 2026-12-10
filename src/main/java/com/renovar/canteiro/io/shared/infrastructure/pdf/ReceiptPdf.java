package com.renovar.canteiro.io.shared.infrastructure.pdf;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Recibo simples de uma página: título, texto principal, campos e rodapé. */
public final class ReceiptPdf {
    private static final float MARGIN = 56;
    private static final float WIDTH = PDRectangle.A4.getWidth() - 2 * MARGIN;

    private ReceiptPdf() { }

    public record Field(String label, String value) { }

    public record Document(String title, String issuerName, String issuerDocument, String body,
                           List<Field> fields, String footer) { }

    public static byte[] render(Document document) {
        try (var pdf = new PDDocument(); var output = new ByteArrayOutputStream()) {
            PDFont regular = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            PDFont bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
            var page = new PDPage(PDRectangle.A4);
            pdf.addPage(page);
            try (var content = new PDPageContentStream(pdf, page)) {
                float y = PDRectangle.A4.getHeight() - MARGIN;
                y = write(content, bold, 18, document.title(), y, 26);
                if (document.issuerName() != null) y = write(content, bold, 11, document.issuerName(), y, 15);
                if (document.issuerDocument() != null) y = write(content, regular, 10, document.issuerDocument(), y, 15);
                y -= 4;
                content.setLineWidth(0.6f);
                content.moveTo(MARGIN, y);
                content.lineTo(MARGIN + WIDTH, y);
                content.stroke();
                y -= 22;
                for (String line : wrap(regular, 12, document.body())) y = write(content, regular, 12, line, y, 17);
                y -= 12;
                for (Field field : document.fields()) {
                    if (field.value() == null || field.value().isBlank()) continue;
                    String label = field.label() + ": ";
                    float labelWidth = width(bold, 10, label);
                    List<String> lines = wrap(regular, 10, field.value(), WIDTH - labelWidth);
                    content.beginText();
                    content.setFont(bold, 10);
                    content.newLineAtOffset(MARGIN, y);
                    content.showText(safe(bold, label));
                    content.setFont(regular, 10);
                    content.showText(safe(regular, lines.getFirst()));
                    content.endText();
                    y -= 14;
                    for (String extra : lines.subList(1, lines.size())) {
                        content.beginText();
                        content.setFont(regular, 10);
                        content.newLineAtOffset(MARGIN + labelWidth, y);
                        content.showText(safe(regular, extra));
                        content.endText();
                        y -= 14;
                    }
                }
                if (document.footer() != null) {
                    y = Math.min(y - 30, 120);
                    for (String line : wrap(regular, 8, document.footer())) y = write(content, regular, 8, line, y, 11);
                }
            }
            pdf.save(output);
            return output.toByteArray();
        } catch (IOException exception) {
            throw new UncheckedIOException("Não foi possível gerar o recibo.", exception);
        }
    }

    public static String money(BigDecimal amount, String currency) {
        NumberFormat format = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("pt-BR"));
        format.setCurrency(java.util.Currency.getInstance(currency));
        return format.format(amount).replace(' ', ' ');
    }

    /** Valor por extenso em reais. Ex.: 1.234,56 -> "mil, duzentos e trinta e quatro reais e cinquenta e seis centavos". */
    public static String amountInWords(BigDecimal amount) {
        BigDecimal value = amount.abs().setScale(2, RoundingMode.HALF_UP);
        long reais = value.longValue();
        int cents = value.remainder(BigDecimal.ONE).movePointRight(2).intValue();
        StringBuilder result = new StringBuilder();
        if (reais > 0) {
            result.append(integerInWords(reais));
            boolean exactMillions = reais >= 1_000_000 && reais % 1_000_000 == 0;
            result.append(exactMillions ? " de" : "").append(reais == 1 ? " real" : " reais");
        }
        if (cents > 0) {
            if (!result.isEmpty()) result.append(" e ");
            result.append(integerInWords(cents)).append(cents == 1 ? " centavo" : " centavos");
        }
        return result.isEmpty() ? "zero real" : result.toString();
    }

    private static final String[] UNITS = {"", "um", "dois", "três", "quatro", "cinco", "seis", "sete", "oito", "nove", "dez",
            "onze", "doze", "treze", "quatorze", "quinze", "dezesseis", "dezessete", "dezoito", "dezenove"};
    private static final String[] TENS = {"", "", "vinte", "trinta", "quarenta", "cinquenta", "sessenta", "setenta", "oitenta", "noventa"};
    private static final String[] HUNDREDS = {"", "cento", "duzentos", "trezentos", "quatrocentos", "quinhentos", "seiscentos",
            "setecentos", "oitocentos", "novecentos"};
    private static final String[][] SCALES = {{"", ""}, {"mil", "mil"}, {"milhão", "milhões"}, {"bilhão", "bilhões"}, {"trilhão", "trilhões"}};

    static String integerInWords(long number) {
        if (number == 0) return "zero";
        List<Integer> groups = new ArrayList<>();
        for (long rest = number; rest > 0; rest /= 1000) groups.add((int) (rest % 1000));
        List<String> parts = new ArrayList<>();
        for (int index = groups.size() - 1; index >= 0; index--) {
            int group = groups.get(index);
            if (group == 0) continue;
            String words = index == 1 && group == 1 ? "" : hundreds(group);
            String scale = index == 0 ? "" : SCALES[index][group == 1 ? 0 : 1];
            parts.add((words + " " + scale).trim());
        }
        StringBuilder result = new StringBuilder();
        for (int index = 0; index < parts.size(); index++) {
            if (index > 0) {
                boolean last = index == parts.size() - 1;
                int lastGroup = groups.getFirst();
                boolean useAnd = last && (lastGroup < 100 || lastGroup % 100 == 0);
                result.append(useAnd ? " e " : last ? " " : ", ");
            }
            result.append(parts.get(index));
        }
        return result.toString();
    }

    private static String hundreds(int value) {
        if (value == 100) return "cem";
        List<String> words = new ArrayList<>();
        if (value >= 100) words.add(HUNDREDS[value / 100]);
        int rest = value % 100;
        if (rest >= 20) {
            words.add(TENS[rest / 10]);
            if (rest % 10 > 0) words.add(UNITS[rest % 10]);
        } else if (rest > 0) {
            words.add(UNITS[rest]);
        }
        return String.join(" e ", words);
    }

    private static float write(PDPageContentStream content, PDFont font, float size, String text, float y, float lead) throws IOException {
        content.beginText();
        content.setFont(font, size);
        content.newLineAtOffset(MARGIN, y);
        content.showText(safe(font, text));
        content.endText();
        return y - lead;
    }

    private static List<String> wrap(PDFont font, float size, String text) throws IOException {
        return wrap(font, size, text, WIDTH);
    }

    private static List<String> wrap(PDFont font, float size, String text, float maxWidth) throws IOException {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.replaceAll("\\s+", " ").trim().split(" ")) {
            String candidate = line.isEmpty() ? word : line + " " + word;
            if (!line.isEmpty() && width(font, size, candidate) > maxWidth) {
                lines.add(line.toString());
                line = new StringBuilder(word);
            } else {
                line = new StringBuilder(candidate);
            }
        }
        lines.add(line.toString());
        return lines;
    }

    private static float width(PDFont font, float size, String text) throws IOException {
        return font.getStringWidth(safe(font, text)) / 1000 * size;
    }

    /** Troca o que a fonte padrão do PDF não sabe desenhar por "?". */
    static String safe(PDFont font, String text) {
        if (text == null) return "";
        StringBuilder result = new StringBuilder(text.length());
        text.codePoints().forEach(codePoint -> {
            String character = new String(Character.toChars(codePoint));
            try {
                font.encode(character);
                result.append(character);
            } catch (IOException | IllegalArgumentException unsupported) {
                result.append(Character.isWhitespace(codePoint) ? " " : "?");
            }
        });
        return result.toString();
    }
}

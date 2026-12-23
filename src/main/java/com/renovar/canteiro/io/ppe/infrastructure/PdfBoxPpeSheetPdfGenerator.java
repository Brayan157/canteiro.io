package com.renovar.canteiro.io.ppe.infrastructure;

import com.renovar.canteiro.io.ppe.application.PpeHandoverService.HandoverView;
import com.renovar.canteiro.io.ppe.application.PpeHandoverService.ItemView;
import com.renovar.canteiro.io.ppe.application.PpeSheetPdfGenerator;
import com.renovar.canteiro.io.ppe.domain.PpeDeliveryUnit;
import com.renovar.canteiro.io.ppe.domain.PpeHandoverRepository.Item;
import com.renovar.canteiro.io.ppe.domain.PpeHandoverRepository.Return;
import com.renovar.canteiro.io.ppe.domain.PpePersonType;
import com.renovar.canteiro.io.ppe.domain.PpeReturnDestination;
import com.renovar.canteiro.io.ppe.domain.PpeReturnReason;
import com.renovar.canteiro.io.ppe.domain.PpeReturnResolution;
import com.renovar.canteiro.io.ppe.domain.PpeSheetContent;
import com.renovar.canteiro.io.ppe.domain.PpeSignatureMethod;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDPageContentStream.AppendMode;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Ficha em A4 deitado, com o termo no alto e uma linha por EPI, como as fichas em papel. */
@Component
class PdfBoxPpeSheetPdfGenerator implements PpeSheetPdfGenerator {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final Color INK = new Color(23, 43, 40);
    private static final Color MUTED = new Color(68, 89, 85);
    private static final Color LINE = new Color(207, 220, 216);
    private static final Color PAPER = new Color(240, 247, 244);
    private static final float LEFT = 36;
    private static final float RIGHT = 806;
    private static final float TOP = 565;
    private static final float BOTTOM = 40;
    private static final float SIZE = 8.5f;
    private static final float LEADING = 11;
    private static final float SIGNATURE_HEIGHT = 50;
    /** Altura livre para linhas em uma página de continuação. */
    private static final float ROOM = 410;
    private static final String[] CURRENT_HEADERS = {"Quantidade", "Descrição do EPI", "CA", "Validade do CA", "Trocar até", "Entrega", "Assinatura"};
    private static final float[] CURRENT_COLUMNS = {36, 112, 372, 442, 516, 584, 650, 806};
    private static final String[] COMPLETE_HEADERS = {"Quantidade", "Descrição do EPI", "CA", "Validade do CA", "Trocar até", "Entrega", "Devolução", "Assinatura"};
    private static final float[] COMPLETE_COLUMNS = {36, 92, 246, 300, 374, 430, 486, 656, 806};
    /**
     * Quem assina na tela lê este mesmo texto em SignatureDialog.tsx, no frontend: mude os dois juntos.
     * Sem desconto em salário: isso depende de acordo próprio e não cabe em um termo igual para todas as empresas.
     */
    private static final String TERM = "Declaro que recebi os EPIs desta ficha e as orientações sobre como usar, guardar, conservar, limpar e pedir a troca. "
            + "Comprometo-me a usá-los só para a finalidade a que se destinam, a cuidar deles, a avisar logo quando estiverem danificados, vencidos ou perdidos "
            + "e a devolvê-los na troca, na saída ou quando a empresa pedir.";
    private static final String EMPLOYEE_TERM = " Sei que recusar o uso do EPI sem motivo justo é ato faltoso (CLT, art. 158, parágrafo único).";
    private static final String SIGNATURE_RULE = " Cada assinatura vale só para os itens ao lado dela.";

    @Override
    public byte[] render(Document document, Function<UUID, byte[]> signature) throws IOException {
        try (var pdf = new PDDocument(IOUtils.createTempFileOnlyStreamCache()); var output = new ByteArrayOutputStream()) {
            new Writer(pdf, document, signature).write();
            pdf.save(output);
            return output.toByteArray();
        }
    }

    /** Um arquivo por instância: guarda a página atual e a altura já ocupada. */
    private static final class Writer {
        private final PDFont regular = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
        private final PDFont bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
        private final PDDocument pdf;
        private final Document document;
        private final Function<UUID, byte[]> signature;
        private final PDImageXObject logo;
        private final boolean current;
        private final String[] headers;
        private final float[] columns;
        private PDPageContentStream page;
        private float y;

        private Writer(PDDocument pdf, Document document, Function<UUID, byte[]> signature) throws IOException {
            this.pdf = pdf;
            this.document = document;
            this.signature = signature;
            this.logo = image(document.logo());
            this.current = document.content() == PpeSheetContent.CURRENT;
            this.headers = current ? CURRENT_HEADERS : COMPLETE_HEADERS;
            this.columns = current ? CURRENT_COLUMNS : COMPLETE_COLUMNS;
        }

        private void write() throws IOException {
            try {
                for (Sheet sheet : document.sheets()) person(sheet);
            } finally {
                if (page != null) page.close();
            }
            pdf.getDocumentInformation().setTitle(title());
            footers();
        }

        private String title() { return document.receipt() ? "Recibo de entrega de EPI" : "Ficha de fornecimento de EPI"; }

        private void person(Sheet sheet) throws IOException {
            newPage(sheet, false);
            for (HandoverView act : sheet.handovers()) act(sheet, act);
        }

        private void newPage(Sheet sheet, boolean continued) throws IOException {
            if (page != null) page.close();
            var sheetPage = new PDPage(new PDRectangle(PDRectangle.A4.getHeight(), PDRectangle.A4.getWidth()));
            pdf.addPage(sheetPage);
            page = new PDPageContentStream(pdf, sheetPage);
            y = TOP;
            float textLeft = LEFT;
            if (logo != null) {
                float ratio = Math.min(110f / logo.getWidth(), 34f / logo.getHeight());
                page.drawImage(logo, LEFT, TOP - logo.getHeight() * ratio, logo.getWidth() * ratio, logo.getHeight() * ratio);
                textLeft = LEFT + logo.getWidth() * ratio + 14;
            }
            text(textLeft, TOP - 14, 15, bold, INK, title() + (continued ? " (continuação)" : ""));
            text(textLeft, TOP - 29, 10, regular, MUTED, fit(regular, 10, document.companyName(), 480));
            String period = document.receipt() ? "" : current ? "Só os EPIs em uso hoje" : document.from() == null ? "Ficha completa"
                    : "Período: " + DAY.format(document.from()) + " a " + DAY.format(document.through());
            right(TOP - 14, period);
            right(TOP - 27, (document.receipt() ? "Emitido em " : "Emitida em ") + DAY.format(document.issuedOn()));
            y = TOP - 48;
            var person = sheet.person();
            page.setNonStrokingColor(PAPER);
            page.addRect(LEFT, y - 32, RIGHT - LEFT, 32);
            page.fill();
            boolean external = person.type() == PpePersonType.EXTERNAL;
            field(LEFT + 8, 220, "Nome", person.name());
            field(LEFT + 238, 90, external ? "Vínculo" : "Matrícula", external ? "Pessoa de fora" : person.registrationNumber());
            field(LEFT + 338, external ? 240 : 160, external ? "Função e empresa" : "Função", external ? join(person.jobTitle(), person.employerName()) : person.jobTitle());
            if (!external) field(LEFT + 508, 70, "Admissão", person.admittedOn() == null ? null : DAY.format(person.admittedOn()));
            field(LEFT + 588, 174, "Local de trabalho", person.workName());
            y -= 46;
            if (!continued) {
                for (String line : wrap(regular, SIZE, TERM + (external ? "" : EMPLOYEE_TERM) + SIGNATURE_RULE, RIGHT - LEFT)) {
                    text(LEFT, y, SIZE, regular, INK, line);
                    y -= LEADING;
                }
                y -= 4;
            }
            for (int column = 0; column < headers.length; column++) text(columns[column] + 2, y, SIZE, bold, MUTED, headers[column]);
            y -= 5;
            rule(y, LINE);
            y -= 11;
        }

        private void act(Sheet sheet, HandoverView act) throws IOException {
            var rows = rows(act);
            float first = Math.max(SIGNATURE_HEIGHT, height(rows.getFirst()));
            float whole = Math.max(SIGNATURE_HEIGHT, (float) rows.stream().mapToDouble(this::height).sum());
            // Um ato que cabe em uma página não é partido; um maior continua na seguinte.
            if (whole <= ROOM && y - whole < BOTTOM || y - first < BOTTOM) newPage(sheet, true);
            float start = y;
            signature(act, start);
            for (var row : rows) {
                if (y - height(row) < BOTTOM) {
                    newPage(sheet, true);
                    // A assinatura se repete, para nenhum item ficar sem ela ao lado.
                    start = y;
                    signature(act, start);
                }
                for (int column = 0; column < row.size(); column++) {
                    float at = y;
                    for (String line : row.get(column)) {
                        text(columns[column] + 2, at, SIZE, regular, INK, line);
                        at -= LEADING;
                    }
                }
                y -= height(row);
            }
            y = Math.min(y, start - SIGNATURE_HEIGHT);
            rule(y + 8, LINE);
            y -= 4;
        }

        private float height(List<List<String>> row) {
            return row.stream().mapToInt(List::size).max().orElse(1) * LEADING + 4;
        }

        private List<List<List<String>>> rows(HandoverView act) throws IOException {
            var rows = new ArrayList<List<List<String>>>();
            String date = DAY.format(act.handover().occurredOn());
            for (ItemView view : act.items()) {
                var item = view.item();
                String name = label(item.itemName(), item.sizeLabel()) + (item.used() ? " (usado, higienizado)" : "")
                        + (act.handover().previous() ? "\nJá estava com a pessoa" : "");
                String returned = view.returns().isEmpty() ? "Com a pessoa"
                        : view.returns().stream().map(line -> DAY.format(line.occurredOn()) + ": " + outcome(line)).collect(Collectors.joining("\n"))
                                + (item.held() > 0 ? "\n" + quantity(item.held(), item.deliveryUnit()) + " com a pessoa" : "");
                String quantity = !current ? quantity(item.quantity(), item.deliveryUnit()) : quantity(item.held(), item.deliveryUnit())
                        + (item.held() < item.quantity() ? "\n(recebeu " + item.quantity() + ")" : "");
                rows.add(cells(quantity, name, ca(item), item.hasCa() ? day(item.caExpiresOn()) : "-", day(item.replaceBy()), date, returned));
            }
            for (Return line : act.returns()) {
                rows.add(cells(quantity(line.quantity(), line.deliveryUnit()), "Devolução: " + label(line.itemName(), line.sizeLabel()), "", "", "", date, outcome(line)));
            }
            return rows;
        }

        private List<List<String>> cells(String... values) throws IOException {
            var cells = new ArrayList<List<String>>();
            for (int column = 0; column < columns.length - 2; column++) {
                cells.add(wrap(regular, SIZE, values[column], columns[column + 1] - columns[column] - 8));
            }
            return cells;
        }

        private void signature(HandoverView act, float top) throws IOException {
            float left = columns[columns.length - 2] + 2;
            float width = RIGHT - left;
            var handover = act.handover();
            if (handover.signatureMethod() == PpeSignatureMethod.DRAWN) {
                var drawing = image(signature.apply(handover.id()));
                if (drawing != null) {
                    float ratio = Math.min(width / drawing.getWidth(), 30f / drawing.getHeight());
                    page.drawImage(drawing, left, top + 6 - drawing.getHeight() * ratio, drawing.getWidth() * ratio, drawing.getHeight() * ratio);
                }
            }
            String label = handover.signatureMethod() == null ? "Assinatura pendente"
                    : (handover.signatureMethod() == PpeSignatureMethod.DRAWN ? "Assinada na tela em " : "Assinada no papel, anexada em ")
                            + DAY.format(handover.signedAt().atZone(document.zone()));
            page.setStrokingColor(MUTED);
            page.setLineWidth(0.6f);
            page.moveTo(left, top - 26);
            page.lineTo(RIGHT, top - 26);
            page.stroke();
            text(left, top - 35, 7, regular, MUTED, label);
        }

        private void footers() throws IOException {
            int total = pdf.getNumberOfPages();
            for (int index = 0; index < total; index++) {
                try (var footer = new PDPageContentStream(pdf, pdf.getPage(index), AppendMode.APPEND, true, true)) {
                    page = footer;
                    text(LEFT, 22, 7.5f, regular, MUTED, document.receipt() ? "Emitido pelo Canteiro.io" : "Emitida pelo Canteiro.io");
                    String number = "Página " + (index + 1) + " de " + total;
                    text(RIGHT - width(regular, 7.5f, number), 22, 7.5f, regular, MUTED, number);
                }
            }
        }

        private void field(float x, float width, String label, String value) throws IOException {
            text(x, y - 11, 7.5f, regular, MUTED, label);
            text(x, y - 24, 10, bold, INK, fit(bold, 10, value == null || value.isBlank() ? "-" : value, width));
        }

        private void right(float at, String value) throws IOException {
            text(RIGHT - width(regular, 9, safe(value)), at, 9, regular, MUTED, value);
        }

        private void rule(float at, Color color) throws IOException {
            page.setStrokingColor(color);
            page.setLineWidth(0.6f);
            page.moveTo(LEFT, at);
            page.lineTo(RIGHT, at);
            page.stroke();
        }

        private void text(float x, float at, float size, PDFont font, Color color, String value) throws IOException {
            page.beginText();
            page.setFont(font, size);
            page.setNonStrokingColor(color);
            page.newLineAtOffset(x, at);
            page.showText(safe(value));
            page.endText();
        }

        private String fit(PDFont font, float size, String value, float width) throws IOException {
            String clean = safe(value);
            if (width(font, size, clean) <= width) return clean;
            while (!clean.isEmpty() && width(font, size, clean + "...") > width) clean = clean.substring(0, clean.length() - 1);
            return clean.strip() + "...";
        }

        private List<String> wrap(PDFont font, float size, String value, float width) throws IOException {
            var lines = new ArrayList<String>();
            for (String part : value.split("\\R")) {
                var line = new StringBuilder();
                for (String word : safe(part).split(" +")) {
                    while (width(font, size, word) > width) {
                        int end = word.length();
                        while (end > 1 && width(font, size, word.substring(0, end)) > width) end--;
                        if (!line.isEmpty()) {
                            lines.add(line.toString());
                            line.setLength(0);
                        }
                        lines.add(word.substring(0, end));
                        word = word.substring(end);
                    }
                    if (!line.isEmpty() && width(font, size, line + " " + word) > width) {
                        lines.add(line.toString());
                        line.setLength(0);
                    }
                    line.append(line.isEmpty() ? "" : " ").append(word);
                }
                lines.add(line.toString());
            }
            return lines;
        }

        /** A fonte padrão do PDF não tem todos os caracteres; o que faltar vira interrogação em vez de derrubar a ficha. */
        private String safe(String value) throws IOException {
            var result = new StringBuilder();
            for (int codePoint : value.codePoints().toArray()) {
                String character = Character.toString(codePoint);
                try {
                    regular.encode(character);
                    result.append(character);
                } catch (IllegalArgumentException unsupported) {
                    result.append(Character.isWhitespace(codePoint) ? " " : "?");
                }
            }
            return result.toString();
        }

        private static float width(PDFont font, float size, String value) throws IOException { return font.getStringWidth(value) / 1000 * size; }

        private PDImageXObject image(byte[] content) throws IOException {
            if (content == null) return null;
            BufferedImage image;
            try {
                image = ImageIO.read(new ByteArrayInputStream(content));
            } catch (IOException | RuntimeException unreadable) {
                return null;
            }
            return image == null ? null : LosslessFactory.createFromImage(pdf, image);
        }

        private static String label(String name, String size) { return size == null ? name : name + ", tam. " + size; }

        private static String join(String first, String second) {
            return java.util.stream.Stream.of(first, second).filter(value -> value != null && !value.isBlank()).collect(Collectors.joining(", "));
        }

        private static String quantity(int quantity, PpeDeliveryUnit unit) {
            return quantity + (unit == PpeDeliveryUnit.PAIR ? quantity == 1 ? " par" : " pares" : quantity == 1 ? " peça" : " peças");
        }

        private static String ca(Item item) {
            if (!item.hasCa()) return "Sem CA";
            if (item.caNumber() == null) return "Não informado";
            return item.caNumber();
        }

        private static String day(LocalDate date) { return date == null ? "-" : DAY.format(date); }

        private static String outcome(Return line) {
            String quantity = quantity(line.quantity(), line.deliveryUnit()) + ", ";
            return line.destination() == PpeReturnDestination.LOST ? quantity + destination(line) : quantity + reason(line.reason()) + ", " + destination(line);
        }

        private static String reason(PpeReturnReason reason) {
            return switch (reason) {
                case WEAR -> "desgaste";
                case DAMAGE -> "dano";
                case LOSS -> "perda";
                case SIZE -> "troca de tamanho";
                case EXPIRED -> "vencimento";
                case NO_LONGER_NEEDED -> "fim do uso";
            };
        }

        private static String destination(Return line) {
            if (line.destination() == PpeReturnDestination.LOST) return "perdido";
            if (line.destination() == PpeReturnDestination.DISCARDED) return "descartado";
            return line.resolution() == PpeReturnResolution.DISCARDED ? "devolvido e descartado" : "devolvido";
        }
    }
}

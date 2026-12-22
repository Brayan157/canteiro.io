package com.renovar.canteiro.io.workdiary.infrastructure;

import com.renovar.canteiro.io.workdiary.application.DiaryReportPdfGenerator;
import com.renovar.canteiro.io.workdiary.application.DiaryReportService;
import com.renovar.canteiro.io.workdiary.domain.DiaryReport;
import com.renovar.canteiro.io.workdiary.domain.WorkDiary.Cause;
import com.renovar.canteiro.io.workdiary.domain.WorkDiary.Responsibility;
import com.renovar.canteiro.io.workdiary.domain.WorkDiary.WeatherCondition;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary;
import org.springframework.stereotype.Component;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Component
public class PdfBoxDiaryReportPdfGenerator implements DiaryReportPdfGenerator {
    private static final float LEFT = 42;
    private static final float RIGHT = 553;
    private static final float WIDTH = RIGHT - LEFT;
    private static final float BOTTOM = 72;
    private static final Color INK = new Color(23, 43, 40);
    private static final Color MUTED = new Color(68, 89, 85);
    private static final Color LINE = new Color(207, 220, 216);
    private static final Color PAPER = new Color(240, 247, 244);
    private static final Color GREEN = new Color(16, 107, 80);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/uuuu");
    private static final DateTimeFormatter WEEKDAY = DateTimeFormatter.ofPattern("EEE", Locale.forLanguageTag("pt-BR"));
    private static final DateTimeFormatter MOMENT = DateTimeFormatter.ofPattern("dd/MM/uuuu 'às' HH:mm");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    @Override
    public byte[] render(Document document) throws IOException {
        try (var pdf = new PDDocument(IOUtils.createTempFileOnlyStreamCache()); var output = new ByteArrayOutputStream()) {
            pdf.getDocumentInformation().setTitle("Diário de obra - ocorrências do período");
            var writer = new Writer(pdf, document);
            writer.write();
            pdf.save(output);
            return output.toByteArray();
        }
    }

    /** Um documento por instância: guarda a página atual e a altura já ocupada. */
    private static final class Writer {
        private final PDFont regular = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
        private final PDFont bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
        private final PDDocument pdf;
        private final Document document;
        private final DiaryReport.Source source;
        private PDPageContentStream page;
        private float y;

        private Writer(PDDocument pdf, Document document) {
            this.pdf = pdf;
            this.document = document;
            this.source = document.source();
        }

        private void write() throws IOException {
            try {
                newPage();
                cover();
                summary();
                occurrences();
                days();
                explanation();
            } finally {
                page.close();
            }
            footers();
        }

        private void cover() throws IOException {
            paragraph(bold, 20, INK, "Diário de obra", LEFT, WIDTH, 24);
            paragraph(regular, 12, MUTED, "Ocorrências registradas no período", LEFT, WIDTH, 22);
            field("Empresa", source.companyName() + (source.companyDocument() == null ? ""
                    : "  (" + document(source.companyDocument()) + ")"));
            field("Obra", source.workName() + (source.workReference() == null || source.workReference().isBlank() ? ""
                    : "  (" + source.workReference() + ")"));
            field("Período", DATE.format(document.from()) + " a " + DATE.format(document.through()));
            field("Emitido em", moment(document.issuedAt()));
            field("Código", DiaryReportService.formatCode(document.code()));
            link("Conferir em " + document.verificationUrl(), document.verificationUrl() + "#" + document.code());
            if (!document.filter().isEmpty()) {
                y -= 6;
                String selected = java.util.Arrays.stream(Responsibility.values()).filter(document.filter()::contains)
                        .map(Writer::label).collect(Collectors.joining(", "));
                notice("PDF filtrado. Mostra só ocorrências com responsável informado: " + selected + ". "
                        + (document.omitted() == 0 ? "Nenhuma ocorrência do período ficou de fora."
                        : document.omitted() == 1 ? "1 ocorrência do período ficou de fora."
                        : document.omitted() + " ocorrências do período ficaram de fora."));
            }
        }

        private void summary() throws IOException {
            section("Resumo");
            long total = document.from().datesUntil(document.through().plusDays(1)).count();
            long closed = source.days().stream().filter(DiaryReport.Day::closed).count();
            field("Dias do período", total + "  (" + source.days().size() + " com diário, "
                    + (total - source.days().size()) + " sem diário)");
            field("Situação dos diários", closed + (closed == 1 ? " fechado, " : " fechados, ")
                    + (source.days().size() - closed) + (source.days().size() - closed == 1 ? " aberto" : " abertos"));
            field("Ocorrências", String.valueOf(document.occurrences().size()));
            if (document.occurrences().isEmpty()) {
                return;
            }
            y -= 8;
            row(true, "Responsável informado", "Ocorrências", "Soma dos impactos informados");
            var groups = document.occurrences().stream().collect(Collectors.groupingBy(
                    item -> java.util.Optional.ofNullable(item.responsibility())));
            for (var responsibility : Responsibility.values()) {
                group(label(responsibility), groups.get(java.util.Optional.of(responsibility)));
            }
            group("Não classificada", groups.get(java.util.Optional.<Responsibility>empty()));
        }

        private void group(String label, List<DiaryReport.Occurrence> items) throws IOException {
            if (items == null) {
                return;
            }
            var informed = items.stream().filter(item -> impact(item) != null).toList();
            String sum = informed.isEmpty() ? "Não informado"
                    : days(informed.stream().map(Writer::impact).reduce(BigDecimal.ZERO, BigDecimal::add))
                    + (informed.size() == items.size() ? "" : "  (" + (items.size() - informed.size()) + " sem impacto informado)");
            row(false, label, String.valueOf(items.size()), sum);
        }

        private void occurrences() throws IOException {
            section("Ocorrências");
            if (document.occurrences().isEmpty()) {
                paragraph(regular, 10, INK, document.filter().isEmpty() ? "Nenhuma ocorrência registrada no período."
                        : "Nenhuma ocorrência com o responsável escolhido.", LEFT, WIDTH, 14);
                return;
            }
            Map<LocalDate, DiaryReport.Day> byDate = source.days().stream()
                    .collect(Collectors.toMap(DiaryReport.Day::date, Function.identity()));
            int number = 0;
            for (var item : document.occurrences()) {
                number++;
                ensure(90);
                fill(LEFT, y - 6, WIDTH, 18, PAPER);
                text(LEFT + 6, y, 10.5f, bold, INK, number + ".  " + DATE.format(item.date()) + ", " + WEEKDAY.format(item.date()));
                var day = byDate.get(item.date());
                rightText(RIGHT - 6, y, 9, regular, MUTED, day.closed() ? "Dia fechado" : "Dia aberto, ainda pode mudar");
                y -= 22;
                paragraph(regular, 10.5f, INK, item.description(), LEFT, WIDTH, 14);
                y -= 3;
                if (item.delayReason() != null) {
                    field("Motivo do atraso", item.delayReason());
                }
                var classification = item.classification();
                field("Causa", classification == null || classification.cause() == null ? "Não classificada"
                        : label(classification.cause()));
                field("Responsável", item.responsibility() == null ? "Não classificado" : label(item.responsibility()));
                field("Impacto informado", impact(item) == null ? "Não informado" : days(impact(item)));
                if (item.startsAt() != null) {
                    field("Horário", item.endsAt() == null ? "Início às " + time(item.startsAt(), item.date())
                            : time(item.startsAt(), item.date()) + " às " + time(item.endsAt(), item.date()));
                }
                if (item.stoppedAt() != null) {
                    field("Paralisação", "Início às " + time(item.stoppedAt(), item.date())
                            + (item.resumedAt() == null ? "" : ", retomada às " + time(item.resumedAt(), item.date()))
                            + (item.crewDepartedAt() == null ? "" : ", saída da equipe às " + time(item.crewDepartedAt(), item.date())));
                }
                field("Entrou no sistema", moment(item.firstRecordedAt()));
                photos(document.photos().stream().filter(photo -> photo.occurrenceId().equals(item.id())).toList());
                y -= 12;
            }
        }

        private void photos(List<DiaryReport.Photo> photos) throws IOException {
            float gap = 13;
            float cell = (WIDTH - gap) / 2;
            float box = 170;
            for (int index = 0; index < photos.size(); index++) {
                if (index % 2 == 0) {
                    ensure(box + 34);
                }
                float x = LEFT + index % 2 * (cell + gap);
                float top = y;
                float caption = top - box - 11;
                var photo = photos.get(index);
                byte[] bytes = document.photoContent().apply(photo);
                if (bytes == null) {
                    fill(x, top - box, cell, box, PAPER);
                    text(x + 10, top - box / 2, 9, regular, MUTED, "Foto não incluída: o arquivo não passou na conferência.");
                } else {
                    caption = top - draw(DiaryReportPhoto.read(bytes), x, top, cell, box) - 11;
                }
                text(x, caption, 7.5f, regular, MUTED, "Enviada em " + moment(photo.uploadedAt()));
                if (photo.deviceCapturedAt() != null) {
                    text(x, caption - 10, 7.5f, regular, MUTED, "Hora informada pelo celular: " + moment(photo.deviceCapturedAt()));
                }
                if (index % 2 == 1 || index == photos.size() - 1) {
                    y = top - box - 34;
                }
            }
        }

        private float draw(BufferedImage image, float x, float top, float width, float height) throws IOException {
            float scale = Math.min(width / image.getWidth(), height / image.getHeight());
            float drawnWidth = image.getWidth() * scale;
            float drawnHeight = image.getHeight() * scale;
            page.drawImage(JPEGFactory.createFromImage(pdf, image, 0.75f), x, top - drawnHeight, drawnWidth, drawnHeight);
            return drawnHeight;
        }

        private void days() throws IOException {
            section("Dias do período");
            dayRow(true, "Data", "Situação", "Clima", "Trab.", "Ativ.", "Correções", "Último registro");
            Map<LocalDate, DiaryReport.Day> byDate = source.days().stream()
                    .collect(Collectors.toMap(DiaryReport.Day::date, Function.identity()));
            for (var date : document.from().datesUntil(document.through().plusDays(1)).toList()) {
                String label = DATE.format(date) + ", " + WEEKDAY.format(date);
                var day = byDate.get(date);
                if (day == null) {
                    dayRow(false, label, "Sem diário", "", "", "", "", "");
                    continue;
                }
                dayRow(false, label, day.closed() ? "Fechado" : "Aberto",
                        day.weather().isEmpty() ? "Não informado" : day.weather().stream().map(Writer::label).collect(Collectors.joining(", ")),
                        String.valueOf(day.workers()), String.valueOf(day.activities()),
                        day.corrections() + (day.reopenings() == 0 ? "" : " + " + day.reopenings() + " reab."), moment(day.recordedAt()));
                if (day.noExecutionReason() != null) {
                    paragraph(regular, 8.5f, MUTED, "Sem execução: " + day.noExecutionReason(), LEFT + 8, WIDTH - 8, 11);
                }
                if (day.deviceRecordedAt() != null) {
                    paragraph(regular, 8.5f, MUTED, "Preenchido sem internet. Hora informada pelo celular: "
                            + moment(day.deviceRecordedAt()), LEFT + 8, WIDTH - 8, 11);
                }
            }
        }

        private void explanation() throws IOException {
            section("Como ler este documento");
            for (String line : List.of(
                    "Os dados foram informados pela empresa no diário de obra. O impacto em dias é o informado em cada ocorrência: "
                            + "não é o atraso oficial da obra nem um cálculo do cronograma.",
                    "Se duas ocorrências falam do mesmo dia parado, a soma dos impactos pode contar esse dia mais de uma vez.",
                    "Data e hora de envio são do sistema. A hora informada pelo celular depende do relógio do aparelho.",
                    "Correções são alterações feitas depois do primeiro registro do dia. Trab. é a quantidade de trabalhadores e "
                            + "Ativ. a de atividades registradas.",
                    "O código permite conferir se este arquivo é igual ao emitido. Ele não comprova os fatos relatados nem garante "
                            + "validade jurídica.")) {
                paragraph(regular, 9, MUTED, line, LEFT, WIDTH, 12);
                y -= 4;
            }
        }

        private void footers() throws IOException {
            int total = pdf.getNumberOfPages();
            for (int index = 0; index < total; index++) {
                try (var stream = new PDPageContentStream(pdf, pdf.getPage(index), PDPageContentStream.AppendMode.APPEND, true, true)) {
                    page = stream;
                    rule(50);
                    text(LEFT, 36, 8, regular, MUTED, "Código " + DiaryReportService.formatCode(document.code()));
                    rightText(RIGHT, 36, 8, regular, MUTED, "Página " + (index + 1) + " de " + total);
                }
            }
        }

        private void newPage() throws IOException {
            if (page != null) {
                page.close();
            }
            var next = new PDPage(PDRectangle.A4);
            pdf.addPage(next);
            page = new PDPageContentStream(pdf, next, PDPageContentStream.AppendMode.OVERWRITE, true, true);
            fill(0, 834, PDRectangle.A4.getWidth(), 8, GREEN);
            y = 792;
        }

        private void ensure(float height) throws IOException {
            if (y - height < BOTTOM) {
                newPage();
            }
        }

        private void section(String title) throws IOException {
            ensure(70);
            y -= 14;
            text(LEFT, y, 14, bold, GREEN, title);
            y -= 8;
            rule(y);
            y -= 18;
        }

        private void field(String label, String value) throws IOException {
            ensure(14);
            text(LEFT, y, 9.5f, bold, MUTED, label);
            paragraph(regular, 9.5f, INK, value, LEFT + 110, WIDTH - 110, 14);
        }

        private void notice(String value) throws IOException {
            var lines = wrap(bold, 9.5f, value, WIDTH - 20);
            ensure(lines.size() * 13 + 14);
            fill(LEFT, y - (lines.size() - 1) * 13 - 9, WIDTH, lines.size() * 13 + 12, PAPER);
            for (String line : lines) {
                text(LEFT + 10, y, 9.5f, bold, INK, line);
                y -= 13;
            }
            y -= 8;
        }

        private void link(String value, String target) throws IOException {
            text(LEFT + 110, y, 9.5f, regular, GREEN, value);
            var annotation = new PDAnnotationLink();
            annotation.setRectangle(new PDRectangle(LEFT + 110, y - 3, width(regular, 9.5f, value), 13));
            var action = new PDActionURI();
            action.setURI(target);
            annotation.setAction(action);
            var border = new PDBorderStyleDictionary();
            border.setWidth(0);
            annotation.setBorderStyle(border);
            pdf.getPage(pdf.getNumberOfPages() - 1).getAnnotations().add(annotation);
            y -= 16;
        }

        private void row(boolean header, String label, String count, String sum) throws IOException {
            ensure(18);
            if (header) {
                fill(LEFT, y - 6, WIDTH, 18, PAPER);
            }
            var font = header ? bold : regular;
            text(LEFT + 6, y, 9.5f, font, INK, label);
            text(LEFT + 210, y, 9.5f, font, INK, count);
            text(LEFT + 300, y, 9.5f, font, INK, sum);
            y -= 18;
        }

        private void dayRow(boolean header, String... cells) throws IOException {
            if (y - 15 < BOTTOM) {
                newPage();
                if (!header) {
                    dayRow(true, "Data", "Situação", "Clima", "Trab.", "Ativ.", "Correções", "Último registro");
                }
            }
            if (header) {
                fill(LEFT, y - 5, WIDTH, 16, PAPER);
            }
            float[] columns = {4, 92, 156, 276, 308, 340, 408};
            for (int index = 0; index < cells.length; index++) {
                text(LEFT + columns[index], y, 8.5f, header ? bold : regular, INK, cells[index]);
            }
            y -= 15;
        }

        private void paragraph(PDFont font, float size, Color color, String value, float x, float width, float leading)
                throws IOException {
            for (String line : wrap(font, size, value, width)) {
                ensure(leading);
                text(x, y, size, font, color, line);
                y -= leading;
            }
        }

        private List<String> wrap(PDFont font, float size, String value, float width) throws IOException {
            var lines = new ArrayList<String>();
            for (String part : value.strip().split("\\R")) {
                var line = new StringBuilder();
                for (String word : safe(part).split(" +")) {
                    while (width(font, size, word) > width) {
                        int end = word.length();
                        while (end > 1 && width(font, size, word.substring(0, end)) > width) {
                            end--;
                        }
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

        /** A fonte padrão do PDF não tem todos os caracteres, como emojis. */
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

        private float width(PDFont font, float size, String value) throws IOException {
            return font.getStringWidth(value) / 1000 * size;
        }

        private void rightText(float x, float at, float size, PDFont font, Color color, String value) throws IOException {
            text(x - width(font, size, value), at, size, font, color, value);
        }

        private void text(float x, float at, float size, PDFont font, Color color, String value) throws IOException {
            page.beginText();
            page.setNonStrokingColor(color);
            page.setFont(font, size);
            page.newLineAtOffset(x, at);
            page.showText(value);
            page.endText();
        }

        private void fill(float x, float at, float width, float height, Color color) throws IOException {
            page.setNonStrokingColor(color);
            page.addRect(x, at, width, height);
            page.fill();
        }

        private void rule(float at) throws IOException {
            page.setStrokingColor(LINE);
            page.setLineWidth(0.8f);
            page.moveTo(LEFT, at);
            page.lineTo(RIGHT, at);
            page.stroke();
        }

        private String moment(Instant value) {
            return MOMENT.format(value.atZone(source.zone()));
        }

        /** Turno que vira a noite: mostra também a data quando não é a do diário. */
        private String time(Instant value, LocalDate day) {
            var local = value.atZone(source.zone());
            return TIME.format(local) + (local.toLocalDate().equals(day) ? "" : " de " + DATE.format(local));
        }

        private static BigDecimal impact(DiaryReport.Occurrence item) {
            return item.classification() == null ? null : item.classification().impactDays();
        }

        private static String days(BigDecimal value) {
            String number = value.stripTrailingZeros().toPlainString().replace('.', ',');
            return number + (value.signum() > 0 && value.compareTo(BigDecimal.TWO) < 0 ? " dia" : " dias");
        }

        private static String document(String value) {
            String digits = value.replaceAll("\\D", "");
            return digits.length() == 14 ? "CNPJ " + digits.replaceAll("(\\d{2})(\\d{3})(\\d{3})(\\d{4})(\\d{2})", "$1.$2.$3/$4-$5")
                    : digits.length() == 11 ? "CPF " + digits.replaceAll("(\\d{3})(\\d{3})(\\d{3})(\\d{2})", "$1.$2.$3-$4") : value;
        }

        private static String label(Responsibility value) {
            return switch (value) {
                case CLIENT -> "Cliente";
                case COMPANY -> "Empresa executora";
                case THIRD_PARTY -> "Terceiro";
                case NONE -> "Ninguém (ex.: chuva)";
                case UNDETERMINED -> "A apurar";
            };
        }

        private static String label(Cause value) {
            return switch (value) {
                case RAIN -> "Chuva";
                case CLIENT_RELEASE -> "Liberação do cliente";
                case MATERIAL_SHORTAGE -> "Falta de material";
                case DESIGN -> "Projeto";
                case CREW_SHORTAGE -> "Falta de equipe";
                case EQUIPMENT -> "Equipamento";
                case OTHER -> "Outro";
            };
        }

        private static String label(WeatherCondition value) {
            return switch (value) {
                case SUNNY -> "Sol";
                case CLOUDY -> "Nublado";
                case RAIN -> "Chuva";
            };
        }
    }
}

package com.renovar.canteiro.io.employees.application;

import com.renovar.canteiro.io.employees.domain.EmployeeCompensationFrequency;
import com.renovar.canteiro.io.employees.domain.EmployeeDocumentType;
import com.renovar.canteiro.io.employees.domain.EmployeeEmploymentType;
import com.renovar.canteiro.io.employees.domain.EmployeeEthnicity;
import com.renovar.canteiro.io.employees.domain.EmployeeGender;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DataValidationHelper;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Modelo e leitura da planilha de importação de funcionários. As colunas são achadas pelo título, não pela
 * posição, e cada linha junta todos os seus erros para a pessoa corrigir de uma vez.
 */
@Component
public class EmployeeImportSpreadsheet {

    public static final int MAX_ROWS = 1000;
    static final String SHEET = "Funcionários";

    static final String FULL_NAME = "Nome completo";
    static final String PREFERRED_NAME = "Nome de preferência";
    static final String JOB_TITLE = "Cargo";
    static final String DEPARTMENT = "Setor";
    static final String PHONE = "Telefone";
    static final String REGISTRATION = "Matrícula";
    static final String DOCUMENT_TYPE = "Tipo de documento";
    static final String DOCUMENT_NUMBER = "Número do documento";
    static final String PIS = "PIS";
    static final String BIRTH_DATE = "Data de nascimento";
    static final String EMPLOYMENT_TYPE = "Tipo de contratação";
    static final String START_DATE = "Data de admissão";
    static final String END_DATE = "Data de desligamento";
    static final String GENDER = "Gênero";
    static final String ETHNICITY = "Raça/cor";
    static final String COMPENSATION = "Remuneração";
    static final String FREQUENCY = "Frequência da remuneração";

    private static final List<String> COLUMNS = List.of(FULL_NAME, PREFERRED_NAME, JOB_TITLE, DEPARTMENT, PHONE,
            REGISTRATION, DOCUMENT_TYPE, DOCUMENT_NUMBER, PIS, BIRTH_DATE, EMPLOYMENT_TYPE, START_DATE, END_DATE, GENDER,
            ETHNICITY, COMPENSATION, FREQUENCY);
    private static final List<String> REQUIRED = List.of(FULL_NAME, JOB_TITLE, DOCUMENT_TYPE, DOCUMENT_NUMBER,
            BIRTH_DATE, EMPLOYMENT_TYPE, START_DATE, GENDER, COMPENSATION, FREQUENCY);
    private static final List<String> TEXT_COLUMNS = List.of(PHONE, REGISTRATION, DOCUMENT_NUMBER, PIS);
    private static final List<String> DATE_COLUMNS = List.of(BIRTH_DATE, START_DATE, END_DATE);

    private static final Map<EmployeeDocumentType, String> DOCUMENT_LABELS = labels(EmployeeDocumentType.class, Map.of(
            EmployeeDocumentType.CPF, "CPF", EmployeeDocumentType.PASSPORT, "Passaporte",
            EmployeeDocumentType.FOREIGN_TAX_ID, "Documento fiscal estrangeiro",
            EmployeeDocumentType.NATIONAL_ID, "Documento nacional", EmployeeDocumentType.OTHER, "Outro documento"));
    private static final Map<EmployeeEmploymentType, String> EMPLOYMENT_LABELS = labels(EmployeeEmploymentType.class, Map.of(
            EmployeeEmploymentType.EMPLOYEE, "Empregado(a)", EmployeeEmploymentType.CONTRACTOR, "Prestador(a)",
            EmployeeEmploymentType.TEMPORARY, "Temporário(a)", EmployeeEmploymentType.INTERN, "Estagiário(a)",
            EmployeeEmploymentType.APPRENTICE, "Aprendiz"));
    private static final Map<EmployeeGender, String> GENDER_LABELS = labels(EmployeeGender.class, Map.of(
            EmployeeGender.MALE, "Masculino", EmployeeGender.FEMALE, "Feminino", EmployeeGender.NON_BINARY, "Não binário",
            EmployeeGender.OTHER, "Outro", EmployeeGender.PREFER_NOT_TO_INFORM, "Prefiro não informar"));
    private static final Map<EmployeeEthnicity, String> ETHNICITY_LABELS = labels(EmployeeEthnicity.class, Map.of(
            EmployeeEthnicity.WHITE, "Branco", EmployeeEthnicity.BLACK, "Preto", EmployeeEthnicity.BROWN, "Pardo",
            EmployeeEthnicity.ASIAN, "Amarelo", EmployeeEthnicity.INDIGENOUS, "Indígena",
            EmployeeEthnicity.NOT_DECLARED, "Não declarado"));
    private static final Map<EmployeeCompensationFrequency, String> FREQUENCY_LABELS = labels(EmployeeCompensationFrequency.class, Map.of(
            EmployeeCompensationFrequency.MONTHLY, "Mensal", EmployeeCompensationFrequency.DAILY, "Diária",
            EmployeeCompensationFrequency.HOURLY, "Por hora"));
    /** Outros jeitos comuns de escrever o mesmo valor. */
    private static final Map<String, EmployeeEmploymentType> EMPLOYMENT_ALIASES = Map.of(
            "clt", EmployeeEmploymentType.EMPLOYEE, "empregado", EmployeeEmploymentType.EMPLOYEE,
            "empregada", EmployeeEmploymentType.EMPLOYEE, "prestador", EmployeeEmploymentType.CONTRACTOR,
            "pj", EmployeeEmploymentType.CONTRACTOR, "temporario", EmployeeEmploymentType.TEMPORARY,
            "estagiario", EmployeeEmploymentType.INTERN, "estagiaria", EmployeeEmploymentType.INTERN);
    private static final Map<String, EmployeeDocumentType> DOCUMENT_ALIASES = Map.of(
            "rg", EmployeeDocumentType.NATIONAL_ID, "outro", EmployeeDocumentType.OTHER);
    /** Estrito: 31/02 é erro, nunca vira 28/02 em silêncio. */
    private static final DateTimeFormatter BRAZILIAN_DATE = DateTimeFormatter.ofPattern("d/M/uuuu")
            .withResolverStyle(ResolverStyle.STRICT);

    public byte[] template() {
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet(SHEET);
            CellStyle header = workbook.createCellStyle();
            Font bold = workbook.createFont();
            bold.setBold(true);
            header.setFont(bold);
            CellStyle text = workbook.createCellStyle();
            text.setDataFormat(workbook.createDataFormat().getFormat("@"));
            CellStyle date = workbook.createCellStyle();
            date.setDataFormat(workbook.createDataFormat().getFormat("dd/mm/yyyy"));
            Row row = sheet.createRow(0);
            for (int index = 0; index < COLUMNS.size(); index++) {
                String column = COLUMNS.get(index);
                Cell cell = row.createCell(index);
                cell.setCellValue(REQUIRED.contains(column) ? column + " *" : column);
                cell.setCellStyle(header);
                if (TEXT_COLUMNS.contains(column)) sheet.setDefaultColumnStyle(index, text);
                if (DATE_COLUMNS.contains(column)) sheet.setDefaultColumnStyle(index, date);
                sheet.setColumnWidth(index, Math.max(14, column.length() + 4) * 256);
            }
            sheet.createFreezePane(0, 1);
            choices(sheet, DOCUMENT_TYPE, DOCUMENT_LABELS.values());
            choices(sheet, EMPLOYMENT_TYPE, EMPLOYMENT_LABELS.values());
            choices(sheet, GENDER, GENDER_LABELS.values());
            choices(sheet, ETHNICITY, ETHNICITY_LABELS.values());
            choices(sheet, FREQUENCY, FREQUENCY_LABELS.values());
            instructions(workbook.createSheet("Instruções"));
            workbook.write(output);
            return output.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("Não foi possível gerar o modelo da planilha.", exception);
        }
    }

    public List<ParsedRow> parse(byte[] content) {
        if (content == null || content.length == 0) throw new IllegalArgumentException("Envie a planilha .xlsx.");
        try (Workbook workbook = WorkbookFactory.create(new ByteArrayInputStream(content))) {
            Sheet sheet = workbook.getSheet(SHEET);
            if (sheet == null && workbook.getNumberOfSheets() > 0) sheet = workbook.getSheetAt(0);
            if (sheet == null) throw new IllegalArgumentException("A planilha não tem a aba " + SHEET + ".");
            Map<String, Integer> columns = columns(sheet);
            List<ParsedRow> rows = new ArrayList<>();
            for (int index = sheet.getFirstRowNum() + 1; index <= sheet.getLastRowNum(); index++) {
                Row row = sheet.getRow(index);
                if (isEmpty(row, columns)) continue;
                if (rows.size() == MAX_ROWS) {
                    throw new IllegalArgumentException("A planilha pode ter no máximo " + MAX_ROWS + " funcionários por envio.");
                }
                rows.add(readRow(row, index + 1, columns));
            }
            if (rows.isEmpty()) throw new IllegalArgumentException("A planilha não tem nenhum funcionário preenchido.");
            return rows;
        } catch (IOException | RuntimeException exception) {
            if (exception instanceof IllegalArgumentException illegal) throw illegal;
            throw new IllegalArgumentException("Não foi possível ler a planilha. Use o modelo .xlsx baixado do sistema.", exception);
        }
    }

    private ParsedRow readRow(Row row, int spreadsheetRow, Map<String, Integer> columns) {
        Map<String, String> errors = new LinkedHashMap<>();
        String fullName = text(row, columns, FULL_NAME, errors, true);
        String jobTitle = text(row, columns, JOB_TITLE, errors, true);
        EmployeeDocumentType documentType = choice(row, columns, DOCUMENT_TYPE, errors, true, DOCUMENT_LABELS, DOCUMENT_ALIASES);
        String documentNumber = identifier(row, columns, DOCUMENT_NUMBER, errors, true,
                documentType == EmployeeDocumentType.CPF ? 11 : 0);
        LocalDate startDate = date(row, columns, START_DATE, errors, true);
        LocalDate endDate = date(row, columns, END_DATE, errors, false);
        CreateEmployeeCommand command = new CreateEmployeeCommand(
                fullName,
                text(row, columns, PREFERRED_NAME, errors, false),
                jobTitle,
                text(row, columns, DEPARTMENT, errors, false),
                identifier(row, columns, PHONE, errors, false, 0),
                identifier(row, columns, REGISTRATION, errors, false, 0),
                documentType,
                documentNumber,
                identifier(row, columns, PIS, errors, false, 11),
                date(row, columns, BIRTH_DATE, errors, true),
                choice(row, columns, EMPLOYMENT_TYPE, errors, true, EMPLOYMENT_LABELS, EMPLOYMENT_ALIASES),
                startDate,
                endDate,
                endDate == null,
                choice(row, columns, GENDER, errors, true, GENDER_LABELS, Map.of()),
                choice(row, columns, ETHNICITY, errors, false, ETHNICITY_LABELS, Map.of()),
                money(row, columns, errors),
                choice(row, columns, FREQUENCY, errors, true, FREQUENCY_LABELS, Map.of()),
                null);
        return new ParsedRow(spreadsheetRow, command, errors);
    }

    private Map<String, Integer> columns(Sheet sheet) {
        Row header = sheet.getRow(sheet.getFirstRowNum());
        if (header == null) throw new IllegalArgumentException("A primeira linha da planilha precisa ter os títulos das colunas.");
        Map<String, String> known = new HashMap<>();
        COLUMNS.forEach(column -> known.put(key(column), column));
        Map<String, Integer> columns = new HashMap<>();
        for (Cell cell : header) {
            String title = key(raw(cell).replace("*", ""));
            if (known.containsKey(title)) columns.put(known.get(title), cell.getColumnIndex());
        }
        List<String> missing = REQUIRED.stream().filter(column -> !columns.containsKey(column)).toList();
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("Faltam colunas obrigatórias na planilha: " + String.join(", ", missing) + ".");
        }
        return columns;
    }

    private boolean isEmpty(Row row, Map<String, Integer> columns) {
        return row == null || columns.values().stream().allMatch(index -> raw(row.getCell(index)).isBlank());
    }

    private String text(Row row, Map<String, Integer> columns, String column, Map<String, String> errors, boolean required) {
        String value = raw(cell(row, columns, column));
        if (value.isBlank()) {
            if (required) errors.put(column, "Preencha " + column.toLowerCase(Locale.ROOT) + ".");
            return null;
        }
        return value;
    }

    /** Documento, PIS e telefone: um número digitado como número perde zeros à esquerda e casas viram notação científica. */
    private String identifier(Row row, Map<String, Integer> columns, String column, Map<String, String> errors,
                              boolean required, int digits) {
        Cell cell = cell(row, columns, column);
        String value;
        if (cell != null && cell.getCellType() == CellType.NUMERIC) {
            BigDecimal number = BigDecimal.valueOf(cell.getNumericCellValue());
            value = number.stripTrailingZeros().scale() > 0 ? number.toPlainString() : number.toBigInteger().toString();
            if (digits > 0 && value.matches("\\d+") && value.length() < digits) {
                value = "0".repeat(digits - value.length()) + value;
            }
        } else {
            value = raw(cell);
        }
        if (value.isBlank()) {
            if (required) errors.put(column, "Preencha " + column.toLowerCase(Locale.ROOT) + ".");
            return null;
        }
        return value;
    }

    private LocalDate date(Row row, Map<String, Integer> columns, String column, Map<String, String> errors, boolean required) {
        Cell cell = cell(row, columns, column);
        if (cell != null && cell.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) {
            return cell.getLocalDateTimeCellValue().toLocalDate();
        }
        String value = raw(cell);
        if (value.isBlank()) {
            if (required) errors.put(column, "Preencha " + column.toLowerCase(Locale.ROOT) + ".");
            return null;
        }
        try {
            return value.contains("/") ? LocalDate.parse(value, BRAZILIAN_DATE) : LocalDate.parse(value);
        } catch (DateTimeParseException exception) {
            errors.put(column, column + " inválida. Use dd/mm/aaaa.");
            return null;
        }
    }

    /** Devolve a remuneração no formato da API (1234.56), sem passar por ponto flutuante no texto digitado. */
    private String money(Row row, Map<String, Integer> columns, Map<String, String> errors) {
        Cell cell = cell(row, columns, COMPENSATION);
        String value;
        if (cell != null && cell.getCellType() == CellType.NUMERIC) {
            value = BigDecimal.valueOf(cell.getNumericCellValue()).toPlainString();
        } else {
            value = raw(cell).replaceAll("(?i)r\\$", "").replace(" ", "").replace("\u00A0", "");
            if (value.contains(",")) value = value.replace(".", "").replace(",", ".");
            else if (value.matches("\\d{1,3}(\\.\\d{3})+")) value = value.replace(".", "");
        }
        if (value.isBlank()) {
            errors.put(COMPENSATION, "Preencha a remuneração.");
            return null;
        }
        try {
            BigDecimal amount = new BigDecimal(value);
            if (amount.signum() <= 0) {
                errors.put(COMPENSATION, "A remuneração precisa ser maior que zero.");
                return null;
            }
            if (amount.stripTrailingZeros().scale() > 2) {
                errors.put(COMPENSATION, "A remuneração pode ter no máximo 2 casas decimais.");
                return null;
            }
            return amount.setScale(2).toPlainString();
        } catch (NumberFormatException exception) {
            errors.put(COMPENSATION, "Remuneração inválida. Use, por exemplo, 3.500,00.");
            return null;
        }
    }

    private <E extends Enum<E>> E choice(Row row, Map<String, Integer> columns, String column, Map<String, String> errors,
                                         boolean required, Map<E, String> labels, Map<String, E> aliases) {
        String value = raw(cell(row, columns, column));
        if (value.isBlank()) {
            if (required) errors.put(column, "Preencha " + column.toLowerCase(Locale.ROOT) + ".");
            return null;
        }
        String wanted = key(value);
        for (Map.Entry<E, String> label : labels.entrySet()) {
            if (key(label.getValue()).equals(wanted) || label.getKey().name().equalsIgnoreCase(value)) return label.getKey();
        }
        E alias = aliases.get(wanted);
        if (alias != null) return alias;
        errors.put(column, column + " não reconhecido. Use: " + String.join(", ", labels.values()) + ".");
        return null;
    }

    private Cell cell(Row row, Map<String, Integer> columns, String column) {
        Integer index = columns.get(column);
        return index == null ? null : row.getCell(index);
    }

    private String raw(Cell cell) {
        if (cell == null || cell.getCellType() == CellType.BLANK) return "";
        if (cell.getCellType() == CellType.FORMULA) {
            // Usa o resultado que a própria planilha guardou; o servidor não avalia fórmulas.
            return switch (cell.getCachedFormulaResultType()) {
                case STRING -> cell.getStringCellValue().trim();
                case NUMERIC -> BigDecimal.valueOf(cell.getNumericCellValue()).stripTrailingZeros().toPlainString();
                case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
                default -> "";
            };
        }
        return new DataFormatter(Locale.ROOT).formatCellValue(cell).trim();
    }

    /** Compara sem acento, caixa, espaços extras e "(a)": "Empregado(a)" e "empregado" são o mesmo valor. */
    static String key(String value) {
        String plain = Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return plain.toLowerCase(Locale.ROOT).replace("(a)", "").replaceAll("\\s+", " ").trim();
    }

    private void choices(Sheet sheet, String column, java.util.Collection<String> values) {
        DataValidationHelper helper = sheet.getDataValidationHelper();
        int index = COLUMNS.indexOf(column);
        var validation = helper.createValidation(helper.createExplicitListConstraint(values.toArray(String[]::new)),
                new CellRangeAddressList(1, MAX_ROWS, index, index));
        validation.setShowErrorBox(true);
        validation.setSuppressDropDownArrow(true);
        sheet.addValidationData(validation);
    }

    private void instructions(Sheet sheet) {
        List<String> lines = List.of(
                "Como preencher",
                "Preencha um funcionário por linha na aba " + SHEET + ", a partir da linha 2. Não mude os títulos da primeira linha.",
                "As colunas marcadas com * são obrigatórias.",
                "Datas no formato dd/mm/aaaa. Remuneração como 3.500,00.",
                "Deixe a data de desligamento vazia para quem ainda trabalha na empresa.",
                "Sem matrícula, o sistema cria uma automaticamente.",
                "Documento, PIS e matrícula não podem se repetir dentro da empresa.",
                "Até " + MAX_ROWS + " funcionários por envio.",
                "",
                "Valores aceitos",
                DOCUMENT_TYPE + ": " + String.join(", ", DOCUMENT_LABELS.values()),
                EMPLOYMENT_TYPE + ": " + String.join(", ", EMPLOYMENT_LABELS.values()),
                GENDER + ": " + String.join(", ", GENDER_LABELS.values()),
                ETHNICITY + ": " + String.join(", ", ETHNICITY_LABELS.values()),
                FREQUENCY + ": " + String.join(", ", FREQUENCY_LABELS.values()));
        for (int index = 0; index < lines.size(); index++) sheet.createRow(index).createCell(0).setCellValue(lines.get(index));
        sheet.setColumnWidth(0, 110 * 256);
    }

    private static <E extends Enum<E>> Map<E, String> labels(Class<E> type, Map<E, String> values) {
        Map<E, String> ordered = new LinkedHashMap<>();
        for (E constant : type.getEnumConstants()) {
            if (!values.containsKey(constant)) throw new IllegalStateException("Sem rótulo para " + constant);
            ordered.put(constant, values.get(constant));
        }
        return ordered;
    }

    public static String documentLabel(EmployeeDocumentType type) {
        return type == null ? null : DOCUMENT_LABELS.get(type);
    }

    public record ParsedRow(int spreadsheetRow, CreateEmployeeCommand command, Map<String, String> errors) { }
}

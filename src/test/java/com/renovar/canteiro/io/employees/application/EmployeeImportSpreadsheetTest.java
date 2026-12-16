package com.renovar.canteiro.io.employees.application;

import com.renovar.canteiro.io.employees.domain.EmployeeCompensationFrequency;
import com.renovar.canteiro.io.employees.domain.EmployeeEmploymentType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmployeeImportSpreadsheetTest {

    private static final List<String> HEADER = List.of("Nome completo *", "Cargo *", "Tipo de documento *",
            "Número do documento *", "Data de nascimento *", "Tipo de contratação *", "Data de admissão *", "Gênero *",
            "Remuneração *", "Frequência da remuneração *");

    private final EmployeeImportSpreadsheet spreadsheet = new EmployeeImportSpreadsheet();

    @Test
    void rejectsImpossibleDatesInsteadOfAdjustingThem() throws IOException {
        var row = spreadsheet.parse(file(List.of("Ana", "Montadora", "CPF", "52998224725", "20/05/1990", "CLT",
                "31/02/2026", "Feminino", "3.500,00", "Mensal"))).getFirst();
        assertEquals("Data de admissão inválida. Use dd/mm/aaaa.", row.errors().get("Data de admissão"));
        assertNull(row.command().employmentStartDate());
    }

    @Test
    void readsBrazilianMoneyLabelsAndAliases() throws IOException {
        var rows = spreadsheet.parse(file(
                List.of("Ana", "Montadora", "cpf", "52998224725", "20/05/1990", "Empregado(a)", "1/3/2024", "feminino", "R$ 3.500,00", "mensal"),
                List.of("Bruno", "Ajudante", "CPF", "11144477735", "1990-05-20", "PJ", "2024-03-01", "Masculino", "180,5", "Diária"),
                List.of("Caio", "Ajudante", "CPF", "39053344705", "20/05/1990", "Estagiário", "01/03/2024", "Outro", "1.200", "Por hora")));
        rows.forEach(row -> assertTrue(row.errors().isEmpty(), row.errors().toString()));
        assertEquals("3500.00", rows.get(0).command().compensationAmount());
        assertEquals(EmployeeEmploymentType.EMPLOYEE, rows.get(0).command().employmentType());
        assertEquals(LocalDate.of(2024, 3, 1), rows.get(0).command().employmentStartDate());
        assertEquals("180.50", rows.get(1).command().compensationAmount());
        assertEquals(EmployeeEmploymentType.CONTRACTOR, rows.get(1).command().employmentType());
        assertEquals("1200.00", rows.get(2).command().compensationAmount());
        assertEquals(EmployeeCompensationFrequency.HOURLY, rows.get(2).command().compensationFrequency());
        assertEquals(EmployeeEmploymentType.INTERN, rows.get(2).command().employmentType());
    }

    @Test
    void keepsLeadingZerosOfACpfTypedAsNumberAndReportsEveryProblemOfTheRow() throws IOException {
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("Funcionários");
            header(sheet);
            Row row = sheet.createRow(1);
            row.createCell(0).setCellValue("Ana");
            row.createCell(1).setCellValue("Montadora");
            row.createCell(2).setCellValue("CPF");
            row.createCell(3).setCellValue(1234567890d);
            row.createCell(4).setCellValue("20/05/1990");
            row.createCell(5).setCellValue("CLT");
            row.createCell(6).setCellValue("01/03/2024");
            row.createCell(7).setCellValue("Feminino");
            row.createCell(8).setCellValue(3500.5);
            row.createCell(9).setCellValue("Mensal");
            Row broken = sheet.createRow(2);
            broken.createCell(0).setCellValue("Bia");
            broken.createCell(2).setCellValue("Carteira");
            broken.createCell(8).setCellValue("-10");
            workbook.write(output);
            var rows = spreadsheet.parse(output.toByteArray());
            assertEquals("01234567890", rows.get(0).command().documentNumber());
            assertEquals("3500.50", rows.get(0).command().compensationAmount());
            var errors = rows.get(1).errors();
            assertTrue(errors.keySet().containsAll(List.of("Cargo", "Tipo de documento", "Número do documento",
                    "Data de nascimento", "Tipo de contratação", "Data de admissão", "Gênero", "Remuneração",
                    "Frequência da remuneração")), errors.toString());
        }
    }

    @Test
    void rejectsMissingColumnsAndEmptyOrOversizedFiles() throws IOException {
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
                () -> spreadsheet.parse(onlyName()));
        assertTrue(missing.getMessage().startsWith("Faltam colunas obrigatórias na planilha: Cargo"), missing.getMessage());
        assertThrows(IllegalArgumentException.class, () -> spreadsheet.parse(new byte[] {1, 2, 3}));
        assertEquals("A planilha não tem nenhum funcionário preenchido.",
                assertThrows(IllegalArgumentException.class, () -> spreadsheet.parse(file())).getMessage());
        List<List<String>> many = java.util.stream.IntStream.rangeClosed(0, EmployeeImportSpreadsheet.MAX_ROWS)
                .mapToObj(index -> List.of("Pessoa " + index)).toList();
        assertTrue(assertThrows(IllegalArgumentException.class, () -> spreadsheet.parse(file(many.toArray(List[]::new))))
                .getMessage().contains("no máximo 1000"));
    }

    @Test
    void templateHasEveryColumnTheParserReads() throws IOException {
        try (var workbook = org.apache.poi.ss.usermodel.WorkbookFactory.create(new java.io.ByteArrayInputStream(spreadsheet.template()))) {
            Row header = workbook.getSheet("Funcionários").getRow(0);
            assertEquals(17, header.getLastCellNum());
            assertEquals("Frequência da remuneração *", header.getCell(16).getStringCellValue());
        }
        assertEquals("A planilha não tem nenhum funcionário preenchido.",
                assertThrows(IllegalArgumentException.class, () -> spreadsheet.parse(spreadsheet.template())).getMessage());
    }

    private static byte[] onlyName() throws IOException {
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("Funcionários");
            sheet.createRow(0).createCell(0).setCellValue("Nome completo *");
            sheet.createRow(1).createCell(0).setCellValue("Ana");
            workbook.write(output);
            return output.toByteArray();
        }
    }

    @SafeVarargs
    private static byte[] file(List<String>... rows) throws IOException {
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("Funcionários");
            header(sheet);
            for (int line = 0; line < rows.length; line++) {
                Row row = sheet.createRow(line + 1);
                for (int index = 0; index < rows[line].size(); index++) row.createCell(index).setCellValue(rows[line].get(index));
            }
            workbook.write(output);
            return output.toByteArray();
        }
    }

    private static void header(Sheet sheet) {
        Row header = sheet.createRow(0);
        for (int index = 0; index < HEADER.size(); index++) header.createCell(index).setCellValue(HEADER.get(index));
    }
}

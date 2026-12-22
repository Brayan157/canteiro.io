package com.renovar.canteiro.io.workdiary.application;

import com.renovar.canteiro.io.workdiary.domain.DiaryReport;
import com.renovar.canteiro.io.workdiary.domain.WorkDiary;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

public interface DiaryReportPdfGenerator {
    byte[] render(Document document) throws IOException;

    /**
     * @param occurrences somente as incluídas pelo filtro
     * @param omitted ocorrências do período que o filtro deixou de fora
     * @param photoContent bytes conferidos da foto, ou nulo quando o arquivo não passou na conferência
     */
    record Document(DiaryReport.Source source, LocalDate from, LocalDate through, Set<WorkDiary.Responsibility> filter,
                    List<DiaryReport.Occurrence> occurrences, int omitted, List<DiaryReport.Photo> photos,
                    Function<DiaryReport.Photo, byte[]> photoContent, String code, String verificationUrl, Instant issuedAt) {
    }
}

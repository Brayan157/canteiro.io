package com.renovar.canteiro.io.workdiary.domain;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DiaryReportRepository {
    /** Vazio quando a obra não existe na empresa ou ainda não tem fuso configurado. */
    Optional<DiaryReport.Source> readSource(UUID company, UUID work, LocalDate from, LocalDate through);

    void insert(UUID company, DiaryReport report);

    List<DiaryReport> list(UUID company, UUID work, int offset, int limit);

    Optional<DiaryReport> find(UUID company, UUID work, UUID report);

    /** Consulta pública pelo código impresso, sem empresa na sessão. */
    Optional<DiaryReport> findByCode(String code);
}

package com.renovar.canteiro.io.workdiary.infrastructure;

import com.renovar.canteiro.io.workdiary.domain.DiaryReport;
import com.renovar.canteiro.io.workdiary.domain.DiaryReportRepository;
import com.renovar.canteiro.io.workdiary.domain.WorkDiary;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class JdbcDiaryReportRepository implements DiaryReportRepository {
    private static final String PERIOD = """
            WHERE d.company_id = :company AND d.work_id = :work AND d.performed_on BETWEEN :from AND :through
            """;
    private final JdbcClient jdbc;

    @Override
    public Optional<DiaryReport.Source> readSource(UUID company, UUID work, LocalDate from, LocalDate through) {
        return jdbc.sql("""
                SELECT coalesce(nullif(btrim(c.trade_name), ''), c.corporate_name) AS company_name, c.document, o.name,
                       o.reference, z.zone_id
                FROM obra o JOIN company c ON c.id = o.company_id
                JOIN work_diary_zone z ON z.work_id = o.id AND z.company_id = o.company_id
                WHERE o.company_id = :company AND o.id = :work
                """).param("company", company).param("work", work)
                .query((row, index) -> new DiaryReport.Source(row.getString("company_name"), row.getString("document"),
                        row.getString("name"), row.getString("reference"), ZoneId.of(row.getString("zone_id")),
                        days(company, work, from, through), occurrences(company, work, from, through),
                        photos(company, work, from, through))).optional();
    }

    private List<DiaryReport.Day> days(UUID company, UUID work, LocalDate from, LocalDate through) {
        return period("""
                SELECT d.id, d.performed_on, r.closed, r.recorded_at, r.device_recorded_at, r.no_execution_reason,
                       array_to_string(r.weather_conditions, ',') AS weather,
                       (SELECT count(*) FROM work_diary_activity a WHERE a.diary_id = d.id AND a.revision = r.revision) AS activities,
                       (SELECT count(*) FROM (
                            SELECT p.employee_id FROM work_diary_activity_participant p
                            WHERE p.diary_id = d.id AND p.revision = r.revision
                            UNION SELECT t.employee_id FROM work_time_entry t
                            WHERE t.diary_id = d.id AND t.revision = r.revision) people) AS workers,
                       h.corrections, h.reopenings
                FROM work_diary d
                JOIN work_diary_revision r ON r.diary_id = d.id AND r.revision = d.current_revision
                CROSS JOIN LATERAL (
                    SELECT count(*) FILTER (WHERE NOT s.closed AND s.previous = FALSE) AS corrections,
                           count(*) FILTER (WHERE NOT s.closed AND s.previous) AS reopenings
                    FROM (SELECT x.closed, lag(x.closed) OVER (ORDER BY x.revision) AS previous
                          FROM work_diary_revision x WHERE x.diary_id = d.id) s) h
                """ + PERIOD + " ORDER BY d.performed_on", company, work, from, through)
                .query((row, index) -> new DiaryReport.Day(uuid(row, "id"), row.getObject("performed_on", LocalDate.class),
                        row.getBoolean("closed"), instant(row, "recorded_at"), instant(row, "device_recorded_at"),
                        weather(row.getString("weather")), row.getString("no_execution_reason"), row.getInt("activities"),
                        row.getInt("workers"), row.getInt("corrections"), row.getInt("reopenings"))).list();
    }

    private List<DiaryReport.Occurrence> occurrences(UUID company, UUID work, LocalDate from, LocalDate through) {
        return period("""
                SELECT d.performed_on, o.*,
                       (SELECT min(r.recorded_at) FROM work_diary_occurrence f
                        JOIN work_diary_revision r ON r.diary_id = f.diary_id AND r.revision = f.revision
                        WHERE f.diary_id = o.diary_id AND f.occurrence_id = o.occurrence_id) AS first_recorded_at
                FROM work_diary d
                JOIN work_diary_occurrence o ON o.diary_id = d.id AND o.revision = d.current_revision
                """ + PERIOD + " ORDER BY d.performed_on, coalesce(o.starts_at, o.stoppage_starts_at), o.occurrence_id",
                company, work, from, through)
                .query((row, index) -> new DiaryReport.Occurrence(uuid(row, "diary_id"),
                        row.getObject("performed_on", LocalDate.class), uuid(row, "occurrence_id"), row.getString("description"),
                        row.getString("delay_reason"), instant(row, "starts_at"), instant(row, "ends_at"),
                        instant(row, "stoppage_starts_at"), instant(row, "resumed_at"), instant(row, "crew_departed_at"),
                        JdbcWorkDiaryRepository.classification(row), instant(row, "first_recorded_at"))).list();
    }

    private List<DiaryReport.Photo> photos(UUID company, UUID work, LocalDate from, LocalDate through) {
        return period("""
                SELECT p.* FROM work_diary d
                JOIN work_diary_photo p ON p.diary_id = d.id AND p.withdrawn_at IS NULL
                JOIN work_diary_occurrence o ON o.diary_id = d.id AND o.revision = d.current_revision
                    AND o.occurrence_id = p.occurrence_id
                """ + PERIOD + " ORDER BY d.performed_on, p.uploaded_at, p.id", company, work, from, through)
                .query((row, index) -> new DiaryReport.Photo(uuid(row, "id"), uuid(row, "diary_id"), uuid(row, "occurrence_id"),
                        row.getInt("size_bytes"), row.getString("sha256"), instant(row, "uploaded_at"),
                        instant(row, "device_captured_at"))).list();
    }

    @Override
    public void insert(UUID company, DiaryReport report) {
        jdbc.sql("""
                INSERT INTO work_diary_report (id, company_id, work_id, code, company_name, work_name, from_date, through_date,
                    filtered, size_bytes, sha256, issued_by, issued_at)
                VALUES (:id, :company, :work, :code, :companyName, :workName, :from, :through, :filtered, :size, :sha256,
                    :actor, :at)
                """).param("id", report.id()).param("company", company).param("work", report.workId())
                .param("code", report.code()).param("companyName", report.companyName()).param("workName", report.workName())
                .param("from", report.from()).param("through", report.through()).param("filtered", report.filtered())
                .param("size", report.sizeBytes()).param("sha256", report.sha256()).param("actor", report.issuedBy())
                .param("at", report.issuedAt().atOffset(ZoneOffset.UTC)).update();
    }

    @Override
    public List<DiaryReport> list(UUID company, UUID work, int offset, int limit) {
        return jdbc.sql("""
                SELECT * FROM work_diary_report WHERE company_id = :company AND work_id = :work
                ORDER BY issued_at DESC, id LIMIT :limit OFFSET :offset
                """).param("company", company).param("work", work).param("limit", limit).param("offset", offset)
                .query(JdbcDiaryReportRepository::report).list();
    }

    @Override
    public Optional<DiaryReport> find(UUID company, UUID work, UUID report) {
        return jdbc.sql("SELECT * FROM work_diary_report WHERE company_id = :company AND work_id = :work AND id = :id")
                .param("company", company).param("work", work).param("id", report)
                .query(JdbcDiaryReportRepository::report).optional();
    }

    @Override
    public Optional<DiaryReport> findByCode(String code) {
        return jdbc.sql("SELECT * FROM work_diary_report WHERE code = :code").param("code", code)
                .query(JdbcDiaryReportRepository::report).optional();
    }

    private JdbcClient.StatementSpec period(String sql, UUID company, UUID work, LocalDate from, LocalDate through) {
        return jdbc.sql(sql).param("company", company).param("work", work).param("from", from).param("through", through);
    }

    private static DiaryReport report(ResultSet row, int index) throws SQLException {
        return new DiaryReport(uuid(row, "id"), uuid(row, "work_id"), row.getString("code"), row.getString("company_name"),
                row.getString("work_name"), row.getObject("from_date", LocalDate.class),
                row.getObject("through_date", LocalDate.class), row.getBoolean("filtered"), row.getInt("size_bytes"),
                row.getString("sha256"), uuid(row, "issued_by"), instant(row, "issued_at"));
    }

    private static List<WorkDiary.WeatherCondition> weather(String value) {
        return value == null || value.isEmpty() ? List.of()
                : Arrays.stream(value.split(",")).map(WorkDiary.WeatherCondition::valueOf).toList();
    }

    private static UUID uuid(ResultSet row, String name) throws SQLException {
        return row.getObject(name, UUID.class);
    }

    private static Instant instant(ResultSet row, String name) throws SQLException {
        var value = row.getObject(name, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}

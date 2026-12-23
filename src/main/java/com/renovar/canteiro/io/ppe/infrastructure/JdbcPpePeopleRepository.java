package com.renovar.canteiro.io.ppe.infrastructure;

import com.renovar.canteiro.io.ppe.domain.PpePeopleRepository;
import com.renovar.canteiro.io.ppe.domain.PpePersonType;
import com.renovar.canteiro.io.ppe.domain.PpeScope;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.renovar.canteiro.io.ppe.infrastructure.PpeSql.GRANTED_WORKS;
import static com.renovar.canteiro.io.ppe.infrastructure.PpeSql.like;
import static com.renovar.canteiro.io.ppe.infrastructure.PpeSql.scoped;

@Repository
@RequiredArgsConstructor
class JdbcPpePeopleRepository implements PpePeopleRepository {
    /** Só o que sai na ficha. Documento, salário e saúde nem são lidos. */
    private static final String PEOPLE = """
            WITH person AS (
                SELECT 'EMPLOYEE' AS type, e.id, e.full_name AS name, e.registration_number, e.job_title, CAST(NULL AS VARCHAR) AS employer_name,
                    a.work_id, e.active, CAST(NULL AS BIGINT) AS version, e.employment_start_date AS admitted_on
                FROM employee e LEFT JOIN LATERAL (SELECT w.work_id FROM work_assignment w
                    WHERE w.company_id = e.company_id AND w.employee_id = e.id AND w.started_on <= :today AND (w.ended_on IS NULL OR w.ended_on >= :today)
                    ORDER BY w.started_on DESC, w.id LIMIT 1) a ON TRUE
                WHERE e.company_id = :company
                UNION ALL
                SELECT 'EXTERNAL', x.id, x.name, NULL, x.job_title, x.employer_name, x.work_id, x.active, x.version, NULL
                FROM ppe_external_person x WHERE x.company_id = :company)
            """;
    private static final String REACHABLE = " (:all OR p.work_id IN " + GRANTED_WORKS + ")";
    private static final String SAME_PERSON = " h.company_id = :company AND h.cancelled_at IS NULL"
            + " AND (CASE p.type WHEN 'EMPLOYEE' THEN h.employee_id ELSE h.external_person_id END) = p.id ";
    private static final String PENDING = "(SELECT COUNT(*) FROM ppe_handover h WHERE" + SAME_PERSON
            + "AND NOT EXISTS (SELECT 1 FROM ppe_signature s WHERE s.handover_id = h.id))";
    private static final String HELD = "(SELECT COUNT(*) FROM ppe_handover h JOIN ppe_handover_item i ON i.handover_id = h.id WHERE" + SAME_PERSON
            + "AND i.quantity > " + JdbcPpeHandoverRepository.RETURNED + ")";
    private static final String FILTER = " WHERE" + REACHABLE + """
             AND (CAST(:work AS UUID) IS NULL OR p.work_id = :work)
             AND (CAST(:search AS TEXT) IS NULL OR LOWER(p.name) LIKE :search OR LOWER(p.registration_number) LIKE :search
                  OR LOWER(p.job_title) LIKE :search OR LOWER(p.employer_name) LIKE :search)
            """ + " AND (p.active OR " + HELD + " > 0 OR " + PENDING + " > 0) AND (NOT :pending OR " + PENDING + " > 0)";
    private static final String PERSON_COLUMNS = "SELECT p.*, o.name AS work_name";

    private final JdbcClient jdbc;

    @Override
    public Page<PersonRow> people(PpeScope scope, LocalDate today, Filter filter, int page, int size) {
        var rows = filtered(scoped(jdbc, PEOPLE + PERSON_COLUMNS + ", " + HELD + " AS held, " + PENDING + " AS pending"
                + " FROM person p LEFT JOIN obra o ON o.id = p.work_id" + FILTER
                + " ORDER BY LOWER(p.name), p.id LIMIT :size OFFSET :offset", scope), today, filter)
                .param("size", size).param("offset", (long) page * size)
                .query((row, index) -> new PersonRow(person(row), row.getInt("held"), row.getInt("pending"))).list();
        long total = filtered(scoped(jdbc, PEOPLE + "SELECT COUNT(*) FROM person p" + FILTER, scope), today, filter).query(Long.class).single();
        return new PageImpl<>(rows, PageRequest.of(page, size), total);
    }

    @Override
    public Optional<Person> person(PpeScope scope, LocalDate today, PpePersonType type, UUID id) {
        return scoped(jdbc, PEOPLE + PERSON_COLUMNS + " FROM person p LEFT JOIN obra o ON o.id = p.work_id WHERE p.type = :type AND p.id = :id AND"
                + REACHABLE, scope).param("today", today).param("type", type.name()).param("id", id)
                .query((row, index) -> person(row)).optional();
    }

    @Override
    public List<Person> peopleOfWork(UUID company, UUID workId, LocalDate from, LocalDate through, LocalDate today, int limit) {
        return jdbc.sql(PEOPLE + PERSON_COLUMNS + """
                 FROM person p LEFT JOIN obra o ON o.id = p.work_id
                WHERE (p.type = 'EMPLOYEE' AND EXISTS (SELECT 1 FROM work_assignment w WHERE w.company_id = :company AND w.employee_id = p.id
                        AND w.work_id = :work AND w.started_on <= :through AND (w.ended_on IS NULL OR w.ended_on >= :from)))
                   OR (p.type = 'EXTERNAL' AND ((p.work_id = :work AND p.active) OR (:period AND EXISTS (SELECT 1 FROM ppe_handover h
                        WHERE h.company_id = :company AND h.external_person_id = p.id AND h.work_id = :work AND h.cancelled_at IS NULL
                          AND h.occurred_on BETWEEN :from AND :through))))
                ORDER BY LOWER(p.name), p.id LIMIT :limit
                """).param("company", company).param("today", today).param("work", workId).param("period", from != null)
                .param("from", from == null ? today : from).param("through", through == null ? today : through).param("limit", limit)
                .query((row, index) -> person(row)).list();
    }

    @Override
    public void lockPerson(UUID company, PpePersonType type, UUID id) {
        jdbc.sql("SELECT id FROM " + (type == PpePersonType.EMPLOYEE ? "employee" : "ppe_external_person")
                + " WHERE company_id = :company AND id = :id FOR SHARE").param("company", company).param("id", id).query(UUID.class).optional();
    }

    @Override
    public void insertExternal(UUID company, External person, Instant at) {
        jdbc.sql("""
                INSERT INTO ppe_external_person (id, company_id, name, job_title, employer_name, work_id, active, created_at)
                VALUES (:id, :company, :name, :job, :employer, :work, TRUE, :at)
                """).param("id", person.id()).param("company", company).param("name", person.name()).param("job", person.jobTitle())
                .param("employer", person.employerName()).param("work", person.workId()).param("at", at.atOffset(ZoneOffset.UTC)).update();
    }

    @Override
    public boolean updateExternal(UUID company, External person) {
        return jdbc.sql("""
                UPDATE ppe_external_person SET name = :name, job_title = :job, employer_name = :employer, work_id = :work, active = :active,
                    version = version + 1
                WHERE company_id = :company AND id = :id AND version = :version
                """).param("name", person.name()).param("job", person.jobTitle()).param("employer", person.employerName())
                .param("work", person.workId()).param("active", person.active()).param("company", company).param("id", person.id())
                .param("version", person.version()).update() == 1;
    }

    private static JdbcClient.StatementSpec filtered(JdbcClient.StatementSpec query, LocalDate today, Filter filter) {
        return query.param("today", today).param("work", filter.workId()).param("search", like(filter.search())).param("pending", filter.pendingSignature());
    }

    private static Person person(ResultSet row) throws SQLException {
        return new Person(PpePersonType.valueOf(row.getString("type")), row.getObject("id", UUID.class), row.getString("name"),
                row.getString("registration_number"), row.getString("job_title"), row.getString("employer_name"), row.getObject("work_id", UUID.class),
                row.getString("work_name"), row.getBoolean("active"), row.getObject("version", Long.class),
                row.getObject("admitted_on", LocalDate.class));
    }
}

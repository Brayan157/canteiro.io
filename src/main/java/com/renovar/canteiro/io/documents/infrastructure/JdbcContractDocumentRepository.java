package com.renovar.canteiro.io.documents.infrastructure;

import com.renovar.canteiro.io.documents.domain.ContractDocument;
import com.renovar.canteiro.io.documents.domain.ContractDocument.Origin;
import com.renovar.canteiro.io.documents.domain.ContractDocumentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class JdbcContractDocumentRepository implements ContractDocumentRepository {
    private final JdbcClient jdbc;

    @Override
    public Optional<Origin> origin(UUID company, UUID parent, Long employmentVersion, boolean lock) {
        String locking = lock ? " FOR UPDATE" : "";
        if (employmentVersion == null) {
            return jdbc.sql("SELECT work_id FROM contract WHERE company_id = :company AND id = :parent" + locking)
                    .param("company", company).param("parent", parent)
                    .query(UUID.class).optional().map(work -> new Origin(company, parent, work, null, null));
        }
        return jdbc.sql("""
                SELECT employment_id FROM employee_employment_term
                WHERE company_id = :company AND employment_id = :parent AND employment_version = :version
                """ + locking).param("company", company).param("parent", parent).param("version", employmentVersion)
                .query(UUID.class).optional().map(id -> new Origin(company, null, null, id, employmentVersion));
    }

    @Override
    public Optional<ContractDocument> find(Origin origin) {
        String sql = """
                SELECT id, size_bytes, sha256, created_at FROM contract_document WHERE company_id = :company AND
                """;
        var query = origin.employmentVersion() == null
                ? jdbc.sql(sql + "contract_id = :id AND work_id = :work")
                        .param("id", origin.contractId()).param("work", origin.workId())
                : jdbc.sql(sql + "employment_id = :id AND employment_version = :version")
                        .param("id", origin.employmentId()).param("version", origin.employmentVersion());
        return query.param("company", origin.companyId())
                .query((row, index) -> new ContractDocument(row.getObject("id", UUID.class), row.getInt("size_bytes"),
                        row.getString("sha256"), row.getObject("created_at", OffsetDateTime.class).toInstant())).optional();
    }

    @Override
    public void insert(Origin origin, ContractDocument document, UUID actor) {
        jdbc.sql("""
                INSERT INTO contract_document (id, company_id, contract_id, work_id, employment_id, employment_version,
                    size_bytes, sha256, created_by_user_id, created_at)
                VALUES (:id, :company, :contract, :work, :employment, :version, :size, :sha256, :actor, :createdAt)
                """).param("id", document.id()).param("company", origin.companyId())
                .param("contract", origin.contractId()).param("work", origin.workId())
                .param("employment", origin.employmentId()).param("version", origin.employmentVersion())
                .param("size", document.sizeBytes()).param("sha256", document.sha256()).param("actor", actor)
                .param("createdAt", document.createdAt().atOffset(ZoneOffset.UTC)).update();
    }
}

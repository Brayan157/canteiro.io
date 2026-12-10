package com.renovar.canteiro.io.payables.infrastructure;

import com.renovar.canteiro.io.payables.domain.PayableSupplierInvoiceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class JdbcPayableSupplierInvoiceRepository implements PayableSupplierInvoiceRepository {
    private final JdbcClient jdbc;

    @Override
    public boolean lockGroup(UUID companyId, UUID groupId) {
        return jdbc.sql("SELECT id FROM payable_financial_group WHERE company_id = :company AND id = :group FOR UPDATE")
                .param("company", companyId).param("group", groupId).query(UUID.class).optional().isPresent();
    }

    @Override
    public Optional<Source> find(UUID companyId, UUID groupId) {
        return jdbc.sql("""
                SELECT access_key, invoice_number, issued_on, storage_key, source_sha256, size_bytes, uploaded_at
                  FROM payable_supplier_invoice WHERE company_id = :company AND financial_group_id = :group
                """).param("company", companyId).param("group", groupId)
                .query((row, index) -> new Source(groupId, row.getString("access_key"), row.getString("invoice_number"),
                        row.getObject("issued_on", LocalDate.class), row.getString("storage_key"),
                        row.getString("source_sha256"), row.getLong("size_bytes"),
                        row.getObject("uploaded_at", OffsetDateTime.class).toInstant())).optional();
    }

    @Override
    public boolean insert(UUID companyId, UUID uploadedBy, Source source) {
        return jdbc.sql("""
                INSERT INTO payable_supplier_invoice(financial_group_id, company_id, access_key, invoice_number,
                    issued_on, storage_key, source_sha256, size_bytes, uploaded_at, uploaded_by)
                VALUES (:group, :company, :key, :number, :issuedOn, :storageKey, :hash, :size, :uploadedAt, :user)
                ON CONFLICT (company_id, access_key) DO NOTHING
                """).param("group", source.groupId()).param("company", companyId).param("key", source.accessKey())
                .param("number", source.invoiceNumber()).param("issuedOn", source.issuedOn())
                .param("storageKey", source.storageKey()).param("hash", source.sha256()).param("size", source.sizeBytes())
                .param("uploadedAt", source.uploadedAt().atOffset(ZoneOffset.UTC)).param("user", uploadedBy).update() == 1;
    }
}

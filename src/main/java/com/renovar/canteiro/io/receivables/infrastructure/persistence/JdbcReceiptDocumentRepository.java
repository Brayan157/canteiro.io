package com.renovar.canteiro.io.receivables.infrastructure.persistence;

import com.renovar.canteiro.io.receivables.domain.ReceiptDocumentRepository;
import com.renovar.canteiro.io.receivables.domain.ReceivableSettlementEntryType;
import com.renovar.canteiro.io.receivables.domain.ReceivableSettlementPaymentMethod;
import com.renovar.canteiro.io.receivables.domain.ReceivableSettlementStatus;
import com.renovar.canteiro.io.shared.domain.CurrencyCode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class JdbcReceiptDocumentRepository implements ReceiptDocumentRepository {
    private static final String ACCOUNT_COLUMNS = "a.id, a.company_id, a.label, a.bank_name, a.branch, a.account_number, a.active, a.created_at";
    private final NamedParameterJdbcTemplate jdbc;

    @Override
    public List<BankAccount> bankAccounts(UUID companyId, boolean includeInactive) {
        return jdbc.query("select " + ACCOUNT_COLUMNS + " from company_bank_account a where a.company_id=:company"
                        + (includeInactive ? "" : " and a.active") + " order by a.active desc, lower(a.label), a.id",
                new MapSqlParameterSource("company", companyId), ACCOUNT);
    }

    @Override
    public Optional<BankAccount> bankAccount(UUID companyId, UUID bankAccountId) {
        return jdbc.query("select " + ACCOUNT_COLUMNS + " from company_bank_account a where a.company_id=:company and a.id=:id",
                new MapSqlParameterSource("company", companyId).addValue("id", bankAccountId), ACCOUNT).stream().findFirst();
    }

    @Override
    public void insertBankAccount(BankAccount account) {
        jdbc.update("""
                insert into company_bank_account (id, company_id, label, bank_name, branch, account_number, active, created_at)
                values (:id, :company, :label, :bank, :branch, :account, true, :createdAt)
                """, new MapSqlParameterSource("id", account.id()).addValue("company", account.companyId())
                .addValue("label", account.label()).addValue("bank", account.bankName()).addValue("branch", account.branch())
                .addValue("account", account.accountNumber()).addValue("createdAt", account.createdAt().atOffset(ZoneOffset.UTC)));
    }

    @Override
    public boolean deactivateBankAccount(UUID companyId, UUID bankAccountId, Instant at) {
        return jdbc.update("update company_bank_account set active=false, deactivated_at=:at where company_id=:company and id=:id and active",
                new MapSqlParameterSource("company", companyId).addValue("id", bankAccountId).addValue("at", at.atOffset(ZoneOffset.UTC))) == 1;
    }

    @Override
    public void linkDestination(UUID companyId, UUID settlementId, UUID bankAccountId) {
        jdbc.update("insert into receivable_settlement_destination (settlement_id, company_id, bank_account_id) values (:settlement, :company, :account)",
                new MapSqlParameterSource("settlement", settlementId).addValue("company", companyId).addValue("account", bankAccountId));
    }

    @Override
    public Map<UUID, BankAccount> destinations(UUID companyId, Collection<UUID> settlementIds) {
        Map<UUID, BankAccount> result = new LinkedHashMap<>();
        if (settlementIds.isEmpty()) return result;
        jdbc.query("select d.settlement_id, " + ACCOUNT_COLUMNS + """
                         from receivable_settlement_destination d
                        join company_bank_account a on a.id=d.bank_account_id and a.company_id=d.company_id
                        where d.company_id=:company and d.settlement_id in (:ids)
                        """, new MapSqlParameterSource("company", companyId).addValue("ids", settlementIds),
                rs -> { result.put(rs.getObject("settlement_id", UUID.class), ACCOUNT.mapRow(rs, 0)); });
        return result;
    }

    @Override
    public void insertAttachment(Attachment value) {
        jdbc.update("""
                insert into receivable_settlement_attachment (id, company_id, settlement_id, original_filename, content_type,
                    content_size, sha256, storage_key, uploaded_by, created_at)
                values (:id, :company, :settlement, :filename, :type, :size, :sha, :key, :by, :createdAt)
                """, new MapSqlParameterSource("id", value.id()).addValue("company", value.companyId())
                .addValue("settlement", value.settlementId()).addValue("filename", value.originalFilename())
                .addValue("type", value.contentType()).addValue("size", value.contentSize()).addValue("sha", value.sha256())
                .addValue("key", value.storageKey()).addValue("by", value.uploadedBy())
                .addValue("createdAt", value.createdAt().atOffset(ZoneOffset.UTC)));
    }

    @Override
    public List<Attachment> attachments(UUID companyId, Collection<UUID> settlementIds) {
        if (settlementIds.isEmpty()) return List.of();
        return jdbc.query("select * from receivable_settlement_attachment where company_id=:company and settlement_id in (:ids) order by created_at, id",
                new MapSqlParameterSource("company", companyId).addValue("ids", settlementIds), ATTACHMENT);
    }

    @Override
    public Optional<Attachment> attachment(UUID companyId, UUID settlementId, UUID attachmentId) {
        return jdbc.query("select * from receivable_settlement_attachment where company_id=:company and settlement_id=:settlement and id=:id",
                new MapSqlParameterSource("company", companyId).addValue("settlement", settlementId).addValue("id", attachmentId),
                ATTACHMENT).stream().findFirst();
    }

    @Override
    public int countAttachments(UUID companyId, UUID settlementId) {
        Integer count = jdbc.queryForObject("select count(*) from receivable_settlement_attachment where company_id=:company and settlement_id=:settlement",
                new MapSqlParameterSource("company", companyId).addValue("settlement", settlementId), Integer.class);
        return count == null ? 0 : count;
    }

    @Override
    public Optional<ReceiptData> receiptData(UUID companyId, UUID settlementId) {
        var params = new MapSqlParameterSource("company", companyId).addValue("settlement", settlementId);
        return jdbc.query("""
                select s.id, s.receivable_id, r.reference, s.received_on, s.amount, s.entry_type, s.status, s.payment_method, s.note,
                    exists(select 1 from receivable_settlement x where x.company_id=s.company_id and x.reversal_of_settlement_id=s.id) reversed,
                    c.currency, c.name contract_name, w.name work_name,
                    co.corporate_name, co.document company_document,
                    coalesce(p.name, f.name) payer_name, coalesce(p.document, f.document) payer_document
                from receivable_settlement s
                join receivable r on r.id=s.receivable_id and r.company_id=s.company_id
                join contract c on c.id=r.contract_id and c.company_id=r.company_id
                join obra w on w.id=c.work_id and w.company_id=c.company_id
                join final_customer f on f.id=w.final_customer_id and f.company_id=w.company_id
                left join final_customer p on p.id=r.payer_customer_id and p.company_id=r.company_id
                join company co on co.id=s.company_id
                where s.company_id=:company and s.id=:settlement
                """, params, (rs, row) -> new ReceiptData(rs.getObject("id", UUID.class), rs.getObject("receivable_id", UUID.class),
                rs.getString("reference"), rs.getObject("received_on", java.time.LocalDate.class), rs.getBigDecimal("amount"),
                ReceivableSettlementEntryType.valueOf(rs.getString("entry_type")), ReceivableSettlementStatus.valueOf(rs.getString("status")),
                ReceivableSettlementPaymentMethod.valueOf(rs.getString("payment_method")), rs.getString("note"), rs.getBoolean("reversed"),
                CurrencyCode.valueOf(rs.getString("currency")), rs.getString("contract_name"), rs.getString("work_name"),
                rs.getString("corporate_name"), rs.getString("company_document"), rs.getString("payer_name"), rs.getString("payer_document"),
                null)).stream().findFirst().map(data -> {
                    BankAccount destination = destinations(companyId, List.of(settlementId)).get(settlementId);
                    return new ReceiptData(data.settlementId(), data.receivableId(), data.receivableReference(), data.receivedOn(), data.amount(),
                            data.entryType(), data.status(), data.paymentMethod(), data.note(), data.reversed(), data.currency(),
                            data.contractName(), data.workName(), data.companyName(), data.companyDocument(), data.payerName(),
                            data.payerDocument(), destination);
                });
    }

    private static final RowMapper<BankAccount> ACCOUNT = (rs, row) -> new BankAccount(rs.getObject("id", UUID.class),
            rs.getObject("company_id", UUID.class), rs.getString("label"), rs.getString("bank_name"), rs.getString("branch"),
            rs.getString("account_number"), rs.getBoolean("active"), instant(rs, "created_at"));

    private static final RowMapper<Attachment> ATTACHMENT = (rs, row) -> new Attachment(rs.getObject("id", UUID.class),
            rs.getObject("company_id", UUID.class), rs.getObject("settlement_id", UUID.class), rs.getString("original_filename"),
            rs.getString("content_type"), rs.getInt("content_size"), rs.getString("sha256"), rs.getString("storage_key"),
            rs.getObject("uploaded_by", UUID.class), instant(rs, "created_at"));

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}

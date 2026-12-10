package com.renovar.canteiro.io.employees.domain;

import com.renovar.canteiro.io.access.domain.AccessAction;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

public record EmployeeComplianceRecord(UUID id, String title, String issuer, ExamType examType, LocalDate recordedOn,
                                       LocalDate validUntil, Instant inactiveAt, UUID renewsRecordId) {
    public String version() {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (Object field : new Object[]{id, title, issuer, examType, recordedOn, validUntil, inactiveAt, renewsRecordId}) {
                String value = Objects.toString(field, "");
                digest.update((value.length() + ":" + value).getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 não está disponível.", ex);
        }
    }

    public enum ExamType { ADMISSIONAL, PERIODIC, RETURN_TO_WORK, RISK_CHANGE, DISMISSAL }

    public enum HistoryScope { ALL, CURRENT, HISTORY }

    public enum Category {
        TRAINING(AccessAction.VIEW_TRAINING_RECORDS, AccessAction.MANAGE_TRAINING_RECORDS),
        ASO(AccessAction.VIEW_OCCUPATIONAL_HEALTH, AccessAction.MANAGE_OCCUPATIONAL_HEALTH),
        EXAM(AccessAction.VIEW_OCCUPATIONAL_HEALTH, AccessAction.MANAGE_OCCUPATIONAL_HEALTH);

        public final AccessAction read;
        public final AccessAction manage;

        Category(AccessAction read, AccessAction manage) {
            this.read = read;
            this.manage = manage;
        }
    }
}

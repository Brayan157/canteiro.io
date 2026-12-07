package com.renovar.canteiro.io.employees.domain;

import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceRecord.Category;

import java.time.Instant;
import java.util.UUID;

public record EmployeeComplianceAttachment(UUID id, String contentType, int sizeBytes, Status status, Instant uploadedAt) {
    public enum Status {
        QUARANTINED, AVAILABLE, REJECTED
    }

    public enum Kind {
        ASO(Category.ASO, AccessAction.VIEW_ASO_ATTACHMENT, "occupational-health", "AsoAttachment"),
        CERTIFICATE(Category.TRAINING, AccessAction.VIEW_TRAINING_CERTIFICATE, "training-certificates", "TrainingCertificate"),
        OCCUPATIONAL_EXAM(Category.EXAM, AccessAction.VIEW_OCCUPATIONAL_EXAM_ATTACHMENT,
                "occupational-exam-attachments", "OccupationalExamAttachment");

        public final Category category;
        public final AccessAction viewFile;
        public final String directory;
        public final String auditEntity;

        Kind(Category category, AccessAction viewFile, String directory, String auditEntity) {
            this.category = category;
            this.viewFile = viewFile;
            this.directory = directory;
            this.auditEntity = auditEntity;
        }
    }

    public record Scope(UUID companyId, UUID employeeId, UUID recordId, Kind kind) {
        public String storageKey(UUID id) {
            return "companies/" + companyId + "/" + kind.directory + "/" + employeeId + "/" + recordId + "/" + id;
        }
    }
}

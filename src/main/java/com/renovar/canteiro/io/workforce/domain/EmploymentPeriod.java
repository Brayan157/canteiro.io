package com.renovar.canteiro.io.workforce.domain;

import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.workforce.domain.EmploymentDates.Kind;
import com.renovar.canteiro.io.workforce.domain.EmploymentDates.Status;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record EmploymentPeriod(UUID id, long version, Kind kind, ChangeOperation operation, LocalDate startedOn,
                               LocalDate plannedEndOn, String reason, UUID recordedByUserId, Instant recordedAt) {
    public Status status(LocalDate asOf, LocalDate endedOn) {
        if (operation == ChangeOperation.CANCEL) {
            return kind == Kind.VACATION ? Status.CANCELLED : Status.REVOKED;
        }
        if (kind == Kind.NOTICE_PERIOD && endedOn != null) {
            return Status.COMPLETED;
        }
        Status dateStatus = EmploymentDates.deadlineStatus(startedOn, plannedEndOn, asOf);
        if (kind == Kind.VACATION) {
            return switch (dateStatus) {
                case END_PASSED -> Status.COMPLETED;
                case ENDS_TODAY -> Status.IN_PROGRESS;
                default -> dateStatus;
            };
        }
        return dateStatus;
    }
}

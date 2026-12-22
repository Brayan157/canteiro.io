package com.renovar.canteiro.io.notifications.domain;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;
import java.util.OptionalInt;

import static org.assertj.core.api.Assertions.assertThat;

class NoticeKindTest {
    /** 22/12/2026 é terça; 25/12/2026 é sexta. */
    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "PROBATION_END,2026-12-22,2027-01-07,-",
            "PROBATION_END,2026-12-22,2027-01-06,15",
            "PROBATION_END,2026-12-22,2027-01-01,15",
            "PROBATION_END,2026-12-22,2026-12-29,7",
            "PROBATION_END,2026-12-22,2026-12-23,1",
            "PROBATION_END,2026-12-22,2026-12-01,1",
            "FIXED_TERM_END,2026-12-22,2026-12-29,7",
            "VACATION_START,2026-12-22,2026-12-30,-",
            "VACATION_START,2026-12-22,2026-12-29,7",
            "VACATION_RETURN,2026-12-22,2026-12-24,-",
            "VACATION_RETURN,2026-12-22,2026-12-23,1",
            "VACATION_RETURN,2026-12-25,2026-12-28,1",
            "ASO_EXPIRY,2026-12-22,2027-01-21,30",
            "TRAINING_EXPIRY,2026-12-22,2026-12-29,7",
            "EXAM_EXPIRY,2026-12-22,2026-12-22,0",
            "PAYABLE_DUE,2026-12-22,2026-12-26,-",
            "PAYABLE_DUE,2026-12-22,2026-12-25,3",
            "PAYABLE_DUE,2026-12-22,2026-12-22,0",
            "PAYABLE_DUE,2026-12-25,2026-12-27,0",
            "PAYABLE_DUE,2026-12-25,2026-12-30,3",
            "PAYABLE_DUE,2026-12-25,2026-12-31,-",
            "RECEIVABLE_OVERDUE,2026-12-22,2026-12-22,-",
            "RECEIVABLE_OVERDUE,2026-12-22,2026-12-21,-1",
            "RECEIVABLE_OVERDUE,2026-12-25,2026-12-26,-",
            "APPROVAL_PENDING,2026-12-22,2026-12-22,-",
            "APPROVAL_PENDING,2026-12-22,2026-12-21,-1",
            "APPROVAL_PENDING,2026-12-28,2026-12-25,-1",
            "WORK_COMPLETION,2026-12-22,2027-01-07,-",
            "WORK_COMPLETION,2026-12-22,2027-01-06,15",
            "WORK_COMPLETION,2026-12-22,2026-12-22,7",
            "WORK_COMPLETION,2026-12-25,2026-12-26,7",
            "WORK_COMPLETION,2026-12-22,2026-12-21,-1",
            "MEASUREMENT_UNBILLED,2026-12-22,2026-12-20,-",
            "MEASUREMENT_UNBILLED,2026-12-22,2026-12-19,-3",
            "INVOICE_MISSING,2026-12-25,2026-12-23,-",
            "INVOICE_MISSING,2026-12-22,2026-12-19,-3",
    })
    void choosesTheClosestMilestoneAndAnticipatesTheWeekendOnFriday(NoticeKind kind, LocalDate today, LocalDate dueOn, Integer expected) {
        assertThat(kind.milestoneReached(dueOn, today))
                .isEqualTo(expected == null ? OptionalInt.empty() : OptionalInt.of(expected));
    }
}

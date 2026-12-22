package com.renovar.canteiro.io.notifications.domain;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.OptionalInt;

/** Tipo de prazo e as antecedências, em dias, da maior para a menor. Negativa: dias depois da data. */
public enum NoticeKind {
    PROBATION_END(NoticeTopic.CONTRACT_END, 15, 7, 1),
    FIXED_TERM_END(NoticeTopic.CONTRACT_END, 15, 7, 1),
    VACATION_START(NoticeTopic.VACATION, 7),
    /** O prazo é o dia da volta; o aviso sai na véspera. */
    VACATION_RETURN(NoticeTopic.VACATION, 1),
    ASO_EXPIRY(NoticeTopic.HEALTH, 30, 7, 0),
    EXAM_EXPIRY(NoticeTopic.HEALTH, 30, 7, 0),
    TRAINING_EXPIRY(NoticeTopic.TRAINING, 30, 7, 0),
    PAYABLE_DUE(NoticeTopic.PAYABLE, 3, 0),
    RECEIVABLE_OVERDUE(NoticeTopic.RECEIVABLE, -1),
    /** Conta a partir do dia do pedido. */
    APPROVAL_PENDING(NoticeTopic.APPROVAL, -1),
    WORK_COMPLETION(NoticeTopic.WORK, 15, 7, -1),
    /** Conta a partir do aceite. */
    MEASUREMENT_UNBILLED(NoticeTopic.MEASUREMENT_BILLING, -3),
    /** Conta a partir da criação da cobrança. */
    INVOICE_MISSING(NoticeTopic.INVOICE, -3);

    public static final int WEEKEND_DAYS = 2;

    private final NoticeTopic topic;
    private final List<Integer> milestones;

    NoticeKind(NoticeTopic topic, Integer... milestones) {
        this.topic = topic;
        this.milestones = List.of(milestones);
    }

    public NoticeTopic topic() {
        return topic;
    }

    /**
     * A antecedência mais próxima do prazo já alcançada hoje. Na sexta, conta também o sábado e o domingo, menos nos
     * avisos de atraso: o que ainda vai vencer no fim de semana não está atrasado.
     */
    public OptionalInt milestoneReached(LocalDate dueOn, LocalDate today) {
        long days = ChronoUnit.DAYS.between(today, dueOn);
        long anticipated = today.getDayOfWeek() == DayOfWeek.FRIDAY ? days - WEEKEND_DAYS : days;
        return milestones.stream().mapToInt(Integer::intValue)
                .filter(milestone -> (milestone < 0 ? days : anticipated) <= milestone).min();
    }
}

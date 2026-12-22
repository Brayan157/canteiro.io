package com.renovar.canteiro.io.notifications.domain;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.OptionalInt;

/** Tipo de prazo e as antecedências, em dias, da maior para a menor. */
public enum NoticeKind {
    PROBATION_END(NoticeTopic.CONTRACT_END, true, 15, 7, 1),
    FIXED_TERM_END(NoticeTopic.CONTRACT_END, true, 15, 7, 1),
    VACATION_START(NoticeTopic.VACATION, true, 7),
    /** O prazo é o dia da volta; o aviso sai na véspera. */
    VACATION_RETURN(NoticeTopic.VACATION, true, 1),
    ASO_EXPIRY(NoticeTopic.HEALTH, true, 30, 7, 0),
    EXAM_EXPIRY(NoticeTopic.HEALTH, true, 30, 7, 0),
    TRAINING_EXPIRY(NoticeTopic.TRAINING, true, 30, 7, 0),
    PAYABLE_DUE(NoticeTopic.PAYABLE, true, 3, 0),
    /** Só depois de vencer; por isso a sexta não adianta o que ainda vai vencer no fim de semana. */
    RECEIVABLE_OVERDUE(NoticeTopic.RECEIVABLE, false, -1);

    public static final int WEEKEND_DAYS = 2;

    private final NoticeTopic topic;
    private final boolean anticipatesWeekend;
    private final List<Integer> milestones;

    NoticeKind(NoticeTopic topic, boolean anticipatesWeekend, Integer... milestones) {
        this.topic = topic;
        this.anticipatesWeekend = anticipatesWeekend;
        this.milestones = List.of(milestones);
    }

    public NoticeTopic topic() {
        return topic;
    }

    /** A antecedência mais próxima do prazo já alcançada hoje. Na sexta, conta também o sábado e o domingo. */
    public OptionalInt milestoneReached(LocalDate dueOn, LocalDate today) {
        LocalDate reference = anticipatesWeekend && today.getDayOfWeek() == DayOfWeek.FRIDAY
                ? today.plusDays(WEEKEND_DAYS) : today;
        long days = ChronoUnit.DAYS.between(reference, dueOn);
        return milestones.stream().mapToInt(Integer::intValue).filter(milestone -> days <= milestone).min();
    }
}

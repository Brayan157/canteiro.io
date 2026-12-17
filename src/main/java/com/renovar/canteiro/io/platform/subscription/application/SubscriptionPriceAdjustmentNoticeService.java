package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.notifications.application.NotificationPort;
import com.renovar.canteiro.io.notifications.domain.EmailNotification;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionPriceAdjustmentService.Adjustment;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.BillingPeriod;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;


import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * E-mails do reajuste agendado, para o e-mail cadastrado da empresa: o aviso logo após o agendamento,
 * o lembrete a partir de 7 dias antes e a confirmação de cancelamento quando o aviso já tinha saído.
 * Cada envio fica marcado na linha do reajuste; uma falha de envio desfaz só aquela marcação e é tentada de novo.
 */
@Service
public class SubscriptionPriceAdjustmentNoticeService {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    public enum Kind { NOTICE, REMINDER, CANCELLATION }

    public record RunResult(int sent, int failed) { }

    private final NamedParameterJdbcTemplate jdbc;
    private final NotificationPort notifications;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public SubscriptionPriceAdjustmentNoticeService(NamedParameterJdbcTemplate jdbc, NotificationPort notifications,
                                                    PlatformTransactionManager transactionManager, Clock clock) {
        this.jdbc = jdbc;
        this.notifications = notifications;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    public RunResult deliverPending() {
        LocalDate today = LocalDate.now(clock.withZone(SubscriptionPriceAdjustmentService.ZONE));
        int sent = 0;
        int failed = 0;
        for (Kind kind : Kind.values()) {
            for (UUID id : due(kind, today)) {
                try {
                    if (Boolean.TRUE.equals(transactions.execute(status -> deliver(kind, id, today)))) sent++;
                } catch (RuntimeException exception) {
                    failed++;
                }
            }
        }
        return new RunResult(sent, failed);
    }

    private List<UUID> due(Kind kind, LocalDate today) {
        return jdbc.queryForList("select a.id from subscription_price_adjustment a where " + condition(kind) + " order by a.seq",
                Map.of("today", today), UUID.class);
    }

    private static String condition(Kind kind) {
        return switch (kind) {
            case NOTICE -> "a.cancelled_at is null and a.notice_sent_at is null and a.effective_on > :today "
                    + SubscriptionPriceAdjustmentService.NOT_SUPERSEDED;
            case REMINDER -> "a.cancelled_at is null and a.notice_sent_at is not null and a.reminder_sent_at is null "
                    + "and a.effective_on > :today and a.effective_on <= cast(:today as date) + " + SubscriptionPriceAdjustmentService.REMINDER_DAYS
                    + " " + SubscriptionPriceAdjustmentService.NOT_SUPERSEDED;
            case CANCELLATION -> "a.cancelled_at is not null and a.notice_sent_at is not null and a.cancellation_notice_sent_at is null";
        };
    }

    private boolean deliver(Kind kind, UUID id, LocalDate today) {
        var adjustment = jdbc.query(SubscriptionPriceAdjustmentService.SELECT + " where a.id = :id and " + condition(kind)
                        + " for update of a skip locked", new MapSqlParameterSource("id", id).addValue("today", today),
                SubscriptionPriceAdjustmentService::adjustment).stream().findFirst().orElse(null);
        if (adjustment == null) return false;
        String email = jdbc.queryForObject("select email from company where id = :id", Map.of("id", adjustment.companyId()), String.class);
        String column = switch (kind) {
            case NOTICE -> "notice_sent_at";
            case REMINDER -> "reminder_sent_at";
            case CANCELLATION -> "cancellation_notice_sent_at";
        };
        jdbc.update("update subscription_price_adjustment set " + column + " = :at where id = :id",
                new MapSqlParameterSource("id", id).addValue("at", java.time.OffsetDateTime.ofInstant(clock.instant(), java.time.ZoneOffset.UTC)));
        notifications.send(email(kind, adjustment, email));
        return true;
    }

    static EmailNotification email(Kind kind, Adjustment adjustment, String recipient) {
        String period = adjustment.billingPeriod() == BillingPeriod.ANNUAL ? "anuidade" : "mensalidade";
        String from = PlatformChargeNoticeNotificationService.brl(adjustment.previousAmount());
        String to = PlatformChargeNoticeNotificationService.brl(adjustment.newAmount());
        String date = adjustment.effectiveOn().format(DATE);
        // Cancelar sem multa vale até a véspera do primeiro vencimento com o novo valor, como na tela.
        String lastDay = adjustment.effectiveOn().minusDays(1).format(DATE);
        String when = adjustment.billingPeriod() == BillingPeriod.ANNUAL
                ? "O novo valor vale a partir da primeira renovacao com vencimento em " + date + " ou depois."
                : "O novo valor vale a partir da primeira fatura com vencimento em " + date + " ou depois.";
        return switch (kind) {
            case NOTICE -> new EmailNotification(recipient, "Canteiro.io - reajuste da sua assinatura",
                    "A " + period + " da sua assinatura do Canteiro.io passa de " + from + " para " + to + ".\n\n"
                            + when + " As faturas anteriores continuam com o valor atual.\n\n"
                            + "Se nao quiser continuar, voce pode cancelar a assinatura sem multa ate " + lastDay
                            + " pela tela Assinatura. O acesso continua ate o fim do periodo ja pago.");
            case REMINDER -> new EmailNotification(recipient, "Canteiro.io - lembrete do reajuste da assinatura",
                    "Lembrete: a " + period + " da sua assinatura do Canteiro.io passa de " + from + " para " + to + ".\n\n"
                            + when + "\n\nAinda da tempo de cancelar sem multa ate " + lastDay + " pela tela Assinatura.");
            case CANCELLATION -> new EmailNotification(recipient, "Canteiro.io - reajuste cancelado",
                    "O reajuste avisado para " + date + " foi cancelado. A " + period
                            + " da sua assinatura do Canteiro.io continua em " + from + ".");
        };
    }
}

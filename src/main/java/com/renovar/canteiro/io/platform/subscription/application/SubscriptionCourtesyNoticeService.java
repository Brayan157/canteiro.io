package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.notifications.application.NotificationPort;
import com.renovar.canteiro.io.notifications.domain.EmailNotification;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionCourtesyService.Courtesy;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.BillingPeriod;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.UUID;

/**
 * E-mail para a empresa quando a cortesia termina: plano, valor combinado e data da primeira cobrança.
 * O envio fica marcado na linha da cortesia; uma falha desfaz só aquela marcação e é tentada de novo.
 */
@Service
public class SubscriptionCourtesyNoticeService {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final String PENDING = " where ended_at is not null and notice_sent_at is null";

    public record RunResult(int sent, int failed) { }

    private final NamedParameterJdbcTemplate jdbc;
    private final NotificationPort notifications;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public SubscriptionCourtesyNoticeService(NamedParameterJdbcTemplate jdbc, NotificationPort notifications,
                                             PlatformTransactionManager transactionManager, Clock clock) {
        this.jdbc = jdbc;
        this.notifications = notifications;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    public RunResult deliverPending() {
        int sent = 0;
        int failed = 0;
        for (UUID id : jdbc.queryForList("select id from subscription_courtesy" + PENDING + " order by seq", Map.of(), UUID.class)) {
            try {
                if (Boolean.TRUE.equals(transactions.execute(status -> deliver(id)))) sent++;
            } catch (RuntimeException exception) {
                failed++;
            }
        }
        return new RunResult(sent, failed);
    }

    private boolean deliver(UUID id) {
        var courtesy = jdbc.query(SubscriptionCourtesyService.SELECT + PENDING + " and id = :id for update skip locked",
                Map.of("id", id), SubscriptionCourtesyService::courtesy).stream().findFirst().orElse(null);
        if (courtesy == null) return false;
        String email = jdbc.queryForObject("select email from company where id = :id", Map.of("id", courtesy.companyId()), String.class);
        jdbc.update("update subscription_courtesy set notice_sent_at = :at where id = :id",
                new MapSqlParameterSource("id", id).addValue("at", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)));
        notifications.send(email(courtesy, email));
        return true;
    }

    static EmailNotification email(Courtesy courtesy, String recipient) {
        boolean annual = courtesy.billingPeriod() == BillingPeriod.ANNUAL;
        String date = courtesy.firstChargeOn().format(DATE);
        return new EmailNotification(recipient, "Canteiro.io - sua assinatura comeca em " + date,
                "Sua cortesia no Canteiro.io terminou e a assinatura combinada ja esta registrada.\n\n"
                        + "Plano: " + courtesy.offerName() + "\n"
                        + "Valor: " + PlatformChargeNoticeNotificationService.brl(courtesy.agreedAmount()) + (annual ? " por ano" : " por mes") + "\n"
                        + "Primeira cobranca: " + date + "\n\n"
                        + "Nada muda no uso: seus dados continuam os mesmos e o periodo de cortesia nao sera cobrado.\n\n"
                        + "Se nao quiser continuar, voce pode cancelar sem multa antes dessa data pela tela Assinatura.");
    }
}

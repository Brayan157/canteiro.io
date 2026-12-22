package com.renovar.canteiro.io.notifications.application;

import com.renovar.canteiro.io.notifications.application.UserNoticeService.VisibleNotice;
import com.renovar.canteiro.io.notifications.domain.DeadlineSource;
import com.renovar.canteiro.io.notifications.domain.NoticeTopic;
import com.renovar.canteiro.io.notifications.domain.UserNoticeRepository;
import com.renovar.canteiro.io.notifications.domain.UserNoticeRepository.Recipient;
import com.renovar.canteiro.io.platform.subscription.application.CompanySubscriptionAccessService;
import com.renovar.canteiro.io.shared.domain.BusinessCalendar;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Manhã dos avisos: gera uma vez por dia útil e envia no máximo um resumo por pessoa. As repetições do agendador só
 * retomam o que falhou. A permissão é conferida ao gerar e de novo ao enviar.
 */
@Slf4j
@Service
public class NoticeDigestService {
    public record RunResult(int sent, int failed) { }

    private final UserNoticeRepository notices;
    private final DeadlineSource deadlines;
    private final UserNoticeService visibility;
    private final CompanySubscriptionAccessService access;
    private final BusinessCalendar calendar;
    private final NotificationPort mail;
    private final UserNoticeProperties properties;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public NoticeDigestService(UserNoticeRepository notices, DeadlineSource deadlines, UserNoticeService visibility,
                               CompanySubscriptionAccessService access, BusinessCalendar calendar, NotificationPort mail,
                               UserNoticeProperties properties, PlatformTransactionManager transactionManager, Clock clock) {
        this.notices = notices;
        this.deadlines = deadlines;
        this.visibility = visibility;
        this.access = access;
        this.calendar = calendar;
        this.mail = mail;
        this.properties = properties;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    public RunResult run() {
        int sent = 0;
        int failed = 0;
        for (UUID company : notices.activeCompanies()) {
            if (!properties.enabledFor(company)) {
                continue;
            }
            try {
                LocalDate today = calendar.today(company);
                if (isWeekend(today) || !receivesNotices(company)) {
                    continue;
                }
                transactions.executeWithoutResult(status -> generate(company, today));
                for (Recipient recipient : notices.activeUsers(company)) {
                    try {
                        if (Boolean.TRUE.equals(transactions.execute(status -> deliver(company, recipient, today)))) {
                            sent++;
                        }
                    } catch (RuntimeException failure) {
                        failed++;
                        log.warn("Falha ao enviar o resumo de avisos do usuário {}: {}. Nova tentativa no próximo ciclo.",
                                recipient.userId(), failure.getClass().getSimpleName());
                    }
                }
            } catch (RuntimeException failure) {
                failed++;
                log.warn("Falha ao gerar os avisos da empresa {}. Nova tentativa no próximo ciclo.", company, failure);
            }
        }
        return new RunResult(sent, failed);
    }

    private static boolean isWeekend(LocalDate date) {
        return date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY;
    }

    private boolean receivesNotices(UUID company) {
        return switch (access.resolveAccessLevel(company)) {
            case FULL, READ_ONLY, DELINQUENT_READ_ONLY -> true;
            case ENDED_READ_ONLY, BLOCKED -> false;
        };
    }

    private void generate(UUID company, LocalDate today) {
        if (!notices.startRun(company, today, clock.instant())) {
            return;
        }
        Map<UUID, UserNoticeService.Audience> audiences = new HashMap<>();
        Set<NoticeTopic> needed = EnumSet.noneOf(NoticeTopic.class);
        for (Recipient recipient : notices.activeUsers(company)) {
            var audience = visibility.audience(company, recipient.userId());
            audiences.put(recipient.userId(), audience);
            needed.addAll(audience.topics());
        }
        for (var deadline : deadlines.open(company, needed, today)) {
            deadline.kind().milestoneReached(deadline.dueOn(), today).ifPresent(milestone -> audiences.forEach((user, audience) -> {
                if (audience.canReceive(deadline)) {
                    notices.add(company, user, deadline, milestone, clock.instant());
                }
            }));
        }
    }

    /** Marca e envia na mesma transação: se o e-mail falhar, os avisos voltam para o próximo ciclo. */
    private boolean deliver(UUID company, Recipient recipient, LocalDate today) {
        Set<UUID> pending = notices.claimForDigest(company, recipient.userId());
        if (pending.isEmpty()) {
            return false;
        }
        Set<NoticeTopic> muted = notices.mutedTopics(company, recipient.userId());
        List<VisibleNotice> items = visibility.visible(company, recipient.userId(), today).stream()
                .filter(item -> pending.contains(item.notice().id()) && !muted.contains(item.deadline().kind().topic()))
                .toList();
        notices.markDigested(company, recipient.userId(), pending,
                items.stream().map(item -> item.notice().id()).toList(), clock.instant());
        if (items.isEmpty()) {
            return false;
        }
        mail.send(NoticeDigestText.email(recipient.email(), items.stream().map(VisibleNotice::deadline).toList(), today,
                properties.appUrl()));
        return true;
    }
}

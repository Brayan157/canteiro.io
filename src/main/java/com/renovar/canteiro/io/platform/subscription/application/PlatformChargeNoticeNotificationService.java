package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.notifications.application.NotificationPort;
import com.renovar.canteiro.io.notifications.domain.EmailNotification;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformCharge;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeNotice;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeNoticeType;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionDunningPolicy;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.List;

@Service
@RequiredArgsConstructor
public class PlatformChargeNoticeNotificationService {

    private final PlatformChargeNoticeDeliveryLifecycleService deliveryLifecycleService;
    private final PlatformChargeRepository platformChargeRepository;
    private final NotificationPort notificationPort;
    private final Clock clock;

    public NotificationDeliveryRunResult deliverPendingNotices() {
        List<PlatformChargeNotice> notices = deliveryLifecycleService.claimPendingDeliveries();
        int delivered = 0;
        int failed = 0;
        int cancelled = 0;
        for (PlatformChargeNotice notice : notices) {
            try {
                PlatformCharge charge = platformChargeRepository.findById(notice.getChargeId())
                        .orElseThrow(() -> new IllegalStateException("Cobrança da plataforma não encontrada."));
                if (!charge.getCompanyId().equals(notice.getCompanyId())
                        || !SubscriptionDunningPolicy.currentNotices(charge, LocalDate.now(clock)).contains(notice.getNoticeType())) {
                    deliveryLifecycleService.cancel(notice.getId());
                    cancelled++;
                    continue;
                }
                notificationPort.send(toEmailNotification(notice, charge));
                deliveryLifecycleService.markDelivered(notice.getId());
                delivered++;
            } catch (RuntimeException exception) {
                deliveryLifecycleService.markFailed(notice.getId(), failureReason(exception));
                failed++;
            }
        }
        return new NotificationDeliveryRunResult(notices.size(), delivered, failed, cancelled);
    }

    private EmailNotification toEmailNotification(PlatformChargeNotice notice, PlatformCharge charge) {
        return new EmailNotification(
                notice.getRecipientEmail(),
                subjectFor(notice.getNoticeType()),
                "Assinatura Canteiro.io • " + brl(charge.getAmount())
                        + "\nVencimento: " + charge.getDueDate().format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))
                        + "\n\n" + messageFor(notice.getNoticeType())
                        + "\n\nConsulte os detalhes na área de assinatura do Canteiro.io."
        );
    }

    /** Mensalidade da plataforma é sempre em reais: R$ 1.970,00. */
    static String brl(BigDecimal amount) {
        return "R$ " + new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.forLanguageTag("pt-BR"))).format(amount);
    }

    private String subjectFor(PlatformChargeNoticeType noticeType) {
        return switch (noticeType) {
            case FIVE_DAYS_BEFORE -> "Canteiro.io - cobrança vence em cinco dias";
            case TOMORROW -> "Canteiro.io - cobrança vence amanhã";
            case BLOCK_TOMORROW -> "Canteiro.io - prazo para evitar bloqueio";
            case PAYMENT_CONFIRMED -> "Canteiro.io - pagamento confirmado";
            case DUE_DATE -> "Canteiro.io - cobrança vence hoje";
            case READ_ONLY -> "Canteiro.io - acesso em modo consulta";
            case DELINQUENT -> "Canteiro.io - assinatura inadimplente";
            case BLOCKED -> "Canteiro.io - acesso bloqueado";
        };
    }

    private String messageFor(PlatformChargeNoticeType noticeType) {
        return switch (noticeType) {
            case FIVE_DAYS_BEFORE -> "Sua mensalidade vence em cinco dias.";
            case TOMORROW -> "Sua mensalidade vence amanhã.";
            case BLOCK_TOMORROW -> "Regularize esta cobrança para evitar o bloqueio a partir de amanhã.";
            case PAYMENT_CONFIRMED -> "Recebemos seu pagamento. O recibo já pode ser consultado.";
            case DUE_DATE -> "O vencimento é hoje. Evite restrições no acesso realizando o pagamento.";
            case READ_ONLY -> "Seu acesso foi alterado para consulta até a regularização do pagamento.";
            case DELINQUENT -> "Sua assinatura permanece inadimplente e o acesso continua somente para consulta.";
            case BLOCKED -> "O acesso da empresa foi bloqueado até a regularização do pagamento.";
        };
    }

    private String failureReason(RuntimeException exception) {
        return exception.getClass().getSimpleName();
    }
}

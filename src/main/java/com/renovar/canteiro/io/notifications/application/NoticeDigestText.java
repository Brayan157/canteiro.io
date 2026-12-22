package com.renovar.canteiro.io.notifications.application;

import com.renovar.canteiro.io.notifications.domain.Deadline;
import com.renovar.canteiro.io.notifications.domain.EmailNotification;
import com.renovar.canteiro.io.notifications.domain.NoticeTopic;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;

/** Texto do resumo. Sem valores; documento de saúde sai sem nome e sem tipo, porque o e-mail pode ser lido por outros. */
final class NoticeDigestText {
    static final int MAX_LINES_PER_TOPIC = 10;
    /** O envio recusa acima de 10.000 caracteres. */
    private static final int MAX_LENGTH = 9_500;
    private static final int MAX_NAME = 80;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private NoticeDigestText() { }

    static EmailNotification email(String recipient, List<Deadline> deadlines, LocalDate today, String appUrl) {
        int total = deadlines.size();
        int lines = MAX_LINES_PER_TOPIC;
        String content = content(deadlines, today, appUrl, lines);
        while (content.length() > MAX_LENGTH && lines > 1) {
            content = content(deadlines, today, appUrl, --lines);
        }
        return new EmailNotification(recipient,
                "Canteiro.io - " + total + (total == 1 ? " aviso para hoje" : " avisos para hoje"), content);
    }

    private static String content(List<Deadline> deadlines, LocalDate today, String appUrl, int maxLines) {
        var text = new StringBuilder("Bom dia! Estes são os seus avisos de ").append(today.format(DATE)).append(".\n");
        for (NoticeTopic topic : NoticeTopic.values()) {
            var items = deadlines.stream().filter(item -> item.kind().topic() == topic)
                    .sorted(Comparator.comparing(Deadline::dueOn)).toList();
            if (items.isEmpty()) {
                continue;
            }
            text.append('\n').append(title(topic)).append('\n');
            items.stream().limit(maxLines)
                    .forEach(item -> text.append("- ").append(line(item, today)).append('\n'));
            if (items.size() > maxLines) {
                text.append("- e mais ").append(items.size() - maxLines).append(" no sistema\n");
            }
        }
        text.append("\nVeja os detalhes no sistema");
        if (appUrl != null && !appUrl.isBlank()) {
            text.append(": ").append(appUrl.trim());
        }
        text.append("\nPara escolher o que recebe por e-mail, abra o sininho e toque em \"E-mails\".");
        return text.toString();
    }

    private static String title(NoticeTopic topic) {
        return switch (topic) {
            case CONTRACT_END -> "Contratos de trabalho";
            case VACATION -> "Férias";
            case HEALTH -> "Documentos de funcionários";
            case TRAINING -> "Cursos e NRs";
            case PAYABLE -> "Contas a pagar";
            case RECEIVABLE -> "Contas a receber";
            case APPROVAL -> "Pedidos esperando aprovação";
            case WORK -> "Prazos de obras";
            case MEASUREMENT_BILLING -> "Medições a cobrar";
            case INVOICE -> "Cobranças sem nota";
        };
    }

    private static String line(Deadline item, LocalDate today) {
        String name = clean(item.subject());
        String detail = clean(item.detail());
        String identified = name + (detail.isEmpty() ? "" : " (" + detail + ")");
        boolean past = item.dueOn().isBefore(today);
        String when = item.dueOn().format(DATE) + " (" + relative(ChronoUnit.DAYS.between(today, item.dueOn())) + ")";
        String expires = (past ? "venceu em " : "vence em ") + when;
        String ends = (past ? "terminou em " : "termina em ") + when;
        return switch (item.kind()) {
            case PROBATION_END -> name + ": a experiência " + ends;
            case FIXED_TERM_END -> name + ": o contrato a prazo " + ends;
            case VACATION_START -> name + ": as férias começam em " + when;
            case VACATION_RETURN -> name + ": volta das férias em " + when;
            case ASO_EXPIRY, EXAM_EXPIRY -> "Documento de funcionário " + expires;
            case TRAINING_EXPIRY -> name + ": " + detail + " " + expires;
            case PAYABLE_DUE, RECEIVABLE_OVERDUE -> identified + ": " + expires;
            case APPROVAL_PENDING -> name + ": pedido em " + detail + " espera aprovação desde " + when;
            case WORK_COMPLETION -> identified + (past ? ": a conclusão estava prevista para " : ": conclusão prevista para ") + when;
            case MEASUREMENT_UNBILLED -> identified + ": aceita em " + when + ", ainda tem valor a cobrar";
            case INVOICE_MISSING -> identified + ": cobrança de " + when + " ainda sem nota";
        };
    }

    static String relative(long days) {
        if (days == 0) {
            return "hoje";
        }
        if (days == 1) {
            return "amanhã";
        }
        if (days == -1) {
            return "ontem";
        }
        return days > 0 ? "em " + days + " dias" : "há " + -days + " dias";
    }

    /** Texto digitado por usuários: uma linha só e tamanho limitado. */
    private static String clean(String value) {
        if (value == null) {
            return "";
        }
        String line = value.replaceAll("[\\p{Cntrl}\\s]+", " ").trim();
        return line.length() <= MAX_NAME ? line : line.substring(0, MAX_NAME - 1) + "…";
    }
}

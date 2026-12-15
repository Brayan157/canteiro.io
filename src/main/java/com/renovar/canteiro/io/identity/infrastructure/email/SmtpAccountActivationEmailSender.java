package com.renovar.canteiro.io.identity.infrastructure.email;

import com.renovar.canteiro.io.identity.application.AccountActivationEmailSender;
import com.renovar.canteiro.io.identity.application.AccountActivationProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

@Component
@RequiredArgsConstructor
public class SmtpAccountActivationEmailSender implements AccountActivationEmailSender {

    private final ObjectProvider<JavaMailSender> javaMailSenderProvider;
    private final AccountActivationProperties accountActivationProperties;

    @Override
    public void send(String email, String rawActivationToken, Instant expiresAt) {
        send(email, rawActivationToken, expiresAt, null);
    }

    @Override
    public void send(String email, String rawActivationToken, Instant expiresAt, Invitation invitation) {
        if (accountActivationProperties.emailFrom() == null || accountActivationProperties.emailFrom().isBlank()) {
            throw new IllegalStateException("O envio do e-mail de ativação não está configurado.");
        }
        JavaMailSender javaMailSender = javaMailSenderProvider.getIfAvailable();
        if (javaMailSender == null) {
            throw new IllegalStateException("O envio de e-mail (SMTP) não está configurado.");
        }

        String activationUrl = accountActivationProperties.frontendActivationUrl()
                + "#activationToken=" + rawActivationToken;
        String expiry = EmailDates.expiry(expiresAt);
        String company = invitation == null ? null : invitation.companyName();
        String inviter = invitation == null ? null : invitation.inviterName();
        String invitedLine = company == null ? null
                : (inviter == null ? "Você foi convidado para acessar a empresa " + company + " no Canteiro.io."
                        : inviter + " convidou você para acessar a empresa " + company + " no Canteiro.io.");
        try {
            MimeMessageHelper message = new MimeMessageHelper(
                    javaMailSender.createMimeMessage(),
                    MimeMessageHelper.MULTIPART_MODE_MIXED_RELATED,
                    StandardCharsets.UTF_8.name()
            );
            message.setFrom(accountActivationProperties.emailFrom());
            message.setTo(email);
            message.setSubject(company == null ? "Ativação de conta - Canteiro.io" : "Convite de " + company + " - Canteiro.io");
            message.setText(
                    (invitedLine == null ? "" : invitedLine + "\n\n")
                            + "Abra o link para criar sua senha e ativar sua conta. Ele vale até " + expiry + ".\n\n"
                            + activationUrl,
                    "<p>Olá,</p>"
                            + (invitedLine == null ? "" : "<p>" + HtmlUtils.htmlEscape(invitedLine, StandardCharsets.UTF_8.name()) + "</p>")
                            + "<p>Para criar sua senha e ativar sua conta, clique no botão abaixo. "
                            + "O link vale até " + expiry + ".</p>"
                            + "<p><a href=\"" + activationUrl + "\" "
                            + "style=\"display:inline-block;padding:12px 20px;background:#2563eb;color:#ffffff;"
                            + "text-decoration:none;border-radius:6px;font-weight:bold\">Ativar minha conta</a></p>"
                            + "<p>Se você não esperava este e-mail, ignore-o.</p>"
            );
            javaMailSender.send(message.getMimeMessage());
        } catch (jakarta.mail.MessagingException exception) {
            throw new IllegalStateException("Não foi possível montar o e-mail de ativação.", exception);
        }
    }
}

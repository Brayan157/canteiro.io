package com.renovar.canteiro.io.identity.infrastructure.email;

import com.renovar.canteiro.io.identity.application.AccountActivationProperties;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.javamail.JavaMailSender;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SmtpAccountActivationEmailSenderTest {

    @Test
    void sendsActivationAsAnEmailButtonAndKeepsTheTokenInTheUrlFragment() throws Exception {
        JavaMailSender javaMailSender = mock(JavaMailSender.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<JavaMailSender> senderProvider = mock(ObjectProvider.class);
        MimeMessage mimeMessage = new MimeMessage(Session.getInstance(new Properties()));
        when(senderProvider.getIfAvailable()).thenReturn(javaMailSender);
        when(javaMailSender.createMimeMessage()).thenReturn(mimeMessage);
        SmtpAccountActivationEmailSender sender = new SmtpAccountActivationEmailSender(
                senderProvider,
                new AccountActivationProperties(
                        Duration.ofHours(24),
                        "no-reply@canteiro.local",
                        "http://localhost:5173/ativar-conta"
                )
        );

        sender.send("owner@example.com", "url-safe-token_123", Instant.parse("2026-09-04T12:00:00Z"));

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        mimeMessage.writeTo(output);
        // The body has non-ASCII text, so it is quoted-printable encoded ("=" becomes "=3D", long lines are
        // soft-wrapped). Parse the serialized message back and assert on the decoded parts instead.
        MimeMessage parsed = new MimeMessage(Session.getInstance(new Properties()),
                new ByteArrayInputStream(output.toByteArray()));
        String decodedBody = decodedText(parsed);
        assertTrue(decodedBody.contains("Ativar minha conta"));
        assertTrue(decodedBody.contains("href=\"http://localhost:5173/ativar-conta#activationToken=url-safe-token_123\""));
        assertFalse(decodedBody.contains("Use o token abaixo"));
        assertTrue(decodedBody.contains("04/09/2026 às 09:00 (horário de Brasília)"));
        assertFalse(decodedBody.contains("2026-09-04T12:00:00Z"));
    }

    @Test
    void companyInvitationNamesTheCompanyAndWhoInvited() throws Exception {
        JavaMailSender javaMailSender = mock(JavaMailSender.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<JavaMailSender> senderProvider = mock(ObjectProvider.class);
        MimeMessage mimeMessage = new MimeMessage(Session.getInstance(new Properties()));
        when(senderProvider.getIfAvailable()).thenReturn(javaMailSender);
        when(javaMailSender.createMimeMessage()).thenReturn(mimeMessage);
        SmtpAccountActivationEmailSender sender = new SmtpAccountActivationEmailSender(senderProvider,
                new AccountActivationProperties(Duration.ofHours(24), "no-reply@canteiro.local", "http://localhost:5173/ativar-conta"));

        sender.send("rafael@example.com", "token", Instant.parse("2026-12-16T16:54:10Z"),
                new com.renovar.canteiro.io.identity.application.AccountActivationEmailSender.Invitation("Ipê Obras", "Marina <Souza>"));

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        mimeMessage.writeTo(output);
        MimeMessage parsed = new MimeMessage(Session.getInstance(new Properties()), new ByteArrayInputStream(output.toByteArray()));
        String decodedBody = decodedText(parsed);
        assertTrue(parsed.getSubject().contains("Convite de Ipê Obras"));
        assertTrue(decodedBody.contains("Marina <Souza> convidou você para acessar a empresa Ipê Obras no Canteiro.io."));
        assertTrue(decodedBody.contains("Marina &lt;Souza&gt; convidou você"));
        assertTrue(decodedBody.contains("16/12/2026 às 13:54 (horário de Brasília)"));
    }

    private static String decodedText(Part part) throws Exception {
        Object content = part.getContent();
        if (content instanceof String text) {
            return text;
        }
        if (content instanceof Multipart multipart) {
            StringBuilder text = new StringBuilder();
            for (int index = 0; index < multipart.getCount(); index++) {
                text.append(decodedText(multipart.getBodyPart(index))).append('\n');
            }
            return text.toString();
        }
        return "";
    }
}

package com.renovar.canteiro.io.identity.infrastructure.email;

import com.renovar.canteiro.io.identity.application.PasswordResetProperties;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.javamail.JavaMailSender;

import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SmtpPasswordResetEmailSenderTest {

    @Test
    void sendsPasswordResetAsAnEmailButtonAndKeepsTheTokenInTheUrlFragment() throws Exception {
        JavaMailSender javaMailSender = mock(JavaMailSender.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<JavaMailSender> senderProvider = mock(ObjectProvider.class);
        MimeMessage mimeMessage = new MimeMessage(Session.getInstance(new Properties()));
        when(senderProvider.getIfAvailable()).thenReturn(javaMailSender);
        when(javaMailSender.createMimeMessage()).thenReturn(mimeMessage);
        SmtpPasswordResetEmailSender sender = new SmtpPasswordResetEmailSender(
                senderProvider,
                new PasswordResetProperties(
                        Duration.ofHours(1),
                        "no-reply@canteiro.local",
                        "http://localhost:5173/redefinir-senha"
                )
        );

        sender.send("owner@example.com", "url-safe-token_123", Instant.parse("2026-09-04T12:00:00Z"));

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        mimeMessage.writeTo(output);
        // Non-ASCII text makes the body quoted-printable; parse it back and assert on the decoded parts.
        String rawMessage = decodedText(new MimeMessage(Session.getInstance(new Properties()), new java.io.ByteArrayInputStream(output.toByteArray())));
        assertTrue(rawMessage.contains("04/09/2026 às 09:00 (horário de Brasília)"));
        assertTrue(rawMessage.contains("Redefinir minha senha"));
        assertTrue(rawMessage.contains("http://localhost:5173/redefinir-senha#passwordResetToken=url-safe-token_123"));
        assertFalse(rawMessage.contains("Use o token abaixo"));
    }

    private static String decodedText(jakarta.mail.Part part) throws Exception {
        Object content = part.getContent();
        if (content instanceof String text) return text;
        if (content instanceof jakarta.mail.Multipart multipart) {
            StringBuilder text = new StringBuilder();
            for (int index = 0; index < multipart.getCount(); index++) text.append(decodedText(multipart.getBodyPart(index))).append('\n');
            return text.toString();
        }
        return "";
    }
}

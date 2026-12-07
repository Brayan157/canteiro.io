package com.renovar.canteiro.io.employees.infrastructure.security;

import com.renovar.canteiro.io.employees.domain.EmployeeComplianceAttachment;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceAttachment.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AsoLocalKeyConfigurationTest {
    @TempDir
    Path secretDirectory;

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(ComplianceAttachmentCryptoConfiguration.class)
            .withPropertyValues("spring.profiles.active=aso-local");

    @Test
    void loadsTheDedicatedKeyFromItsPrivateFileAndBindsBytesToTheExactExam() throws Exception {
        var secret = secretDirectory.resolve("sst.key");
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        Files.writeString(secret, Base64.getEncoder().encodeToString(key) + "\n");
        context.withPropertyValues("security.aso.local-key-file=" + secret).run(application -> {
            assertThat(application).hasSingleBean(ComplianceAttachmentCipher.class);
            var cipher = application.getBean(ComplianceAttachmentCipher.class);
            var scope = new EmployeeComplianceAttachment.Scope(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), Kind.ASO);
            var otherExam = new EmployeeComplianceAttachment.Scope(scope.companyId(), scope.employeeId(), UUID.randomUUID(), Kind.ASO);
            byte[] data = {1, 4, 9, 16};
            var attachment = new EmployeeComplianceAttachment(UUID.randomUUID(), "application/pdf", data.length,
                    EmployeeComplianceAttachment.Status.QUARANTINED, Instant.EPOCH);
            byte[] encrypted = cipher.encrypt(scope, attachment, data);
            assertThat(encrypted).isNotEqualTo(data);
            assertThat(cipher.decrypt(scope, attachment, encrypted)).isEqualTo(data);
            assertThatThrownBy(() -> cipher.decrypt(otherExam, attachment, encrypted))
                    .isInstanceOf(IllegalStateException.class);
        });
    }
}

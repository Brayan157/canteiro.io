package com.renovar.canteiro.io.employees.infrastructure.security;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;

@Configuration
@Profile({"aso-synthetic & !aso-local", "aso-local & !aso-synthetic"})
class ComplianceAttachmentCryptoConfiguration {
    @Bean
    ComplianceAttachmentCipher asoAttachmentCipher(Environment environment,
            @Value("${security.aso.synthetic-key:}") String synthetic,
            @Value("${security.aso.local-key-file:}") String keyFile) {
        return cipher(environment, synthetic, keyFile);
    }

    @Bean
    @Profile("training-certificates")
    ComplianceAttachmentCipher trainingCertificateCipher(Environment environment,
            @Qualifier("asoAttachmentCipher") ComplianceAttachmentCipher aso,
            @Value("${security.training-certificates.synthetic-key:}") String synthetic,
            @Value("${security.training-certificates.local-key-file:/run/training-certificate-key/certificates.key}") String keyFile) {
        var certificate = cipher(environment, synthetic, keyFile);
        if (certificate.usesSameKey(aso)) {
            throw new IllegalStateException("The certificate and ASO encryption keys must differ");
        }
        return certificate;
    }

    private static ComplianceAttachmentCipher cipher(Environment environment, String synthetic, String keyFile) {
        return new ComplianceAttachmentCipher(environment.matchesProfiles("aso-local")
                ? ComplianceAttachmentCipher.readKeyFile(keyFile) : synthetic);
    }

    @Bean
    @Profile("occupational-exam-attachments")
    ComplianceAttachmentCipher occupationalExamAttachmentCipher(Environment environment,
            @Qualifier("asoAttachmentCipher") ComplianceAttachmentCipher aso,
            @Qualifier("trainingCertificateCipher") ObjectProvider<ComplianceAttachmentCipher> certificates,
            @Value("${security.occupational-exam-attachments.synthetic-key:}") String synthetic,
            @Value("${security.occupational-exam-attachments.local-key-file:/run/occupational-exam-key/exams.key}") String keyFile) {
        var exam = cipher(environment, synthetic, keyFile);
        var certificate = certificates.getIfAvailable();
        if (exam.usesSameKey(aso) || certificate != null && exam.usesSameKey(certificate)) {
            throw new IllegalStateException("The occupational exam attachment requires an independent encryption key");
        }
        return exam;
    }
}

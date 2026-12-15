package com.renovar.canteiro.io.employees.infrastructure.security;

import com.renovar.canteiro.io.employees.domain.AsoAttachmentScanner.Verdict;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class OfflineScannerTest {
    @Test
    void missingUnixSocketCannotApproveDocument(@TempDir Path directory) {
        var environment = new MockEnvironment();
        environment.setActiveProfiles("aso-local");
        var scanner = new ClamdAsoAttachmentScanner(environment, 0, directory.resolve("missing.sock").toString());
        assertThat(scanner.scan(new byte[]{1})).isEqualTo(Verdict.INCONCLUSIVE);
    }
}

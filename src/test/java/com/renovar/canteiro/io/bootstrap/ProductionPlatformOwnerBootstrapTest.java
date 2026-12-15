package com.renovar.canteiro.io.bootstrap;

import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.identity.application.AccountActivationProperties;
import com.renovar.canteiro.io.identity.application.ResendAccountActivationService;
import com.renovar.canteiro.io.identity.domain.PlatformUserRepository;
import com.renovar.canteiro.io.identity.domain.User;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import com.renovar.canteiro.io.identity.domain.UserType;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ProductionPlatformOwnerBootstrapTest {

    private static final String EMAIL = "owner@example.test";
    private final MockEnvironment environment = new MockEnvironment().withProperty("bootstrap.owner.email", EMAIL);
    private final JdbcTemplate jdbc = mock();
    private final UserRepository users = mock();
    private final PlatformUserRepository roles = mock();
    private final AuditEventRecorder audit = mock();
    private final ResendAccountActivationService invitations = mock();

    @Test
    void refusesMissingOrMalformedAddressBeforeAccessingDatabase() {
        environment.setProperty("bootstrap.owner.email", "invalid");
        assertRejected();
        verifyNoInteractions(jdbc, users);
    }

    @Test
    void refusesAnotherOwnerEvenWhenAddressDiffers() {
        when(jdbc.queryForList(anyString(), eq(String.class))).thenReturn(List.of("other@example.test"));
        assertRejected();
        verifyNoInteractions(users);
    }

    @Test
    void neverPromotesCompanyAccount() {
        when(users.findByEmail(EMAIL)).thenReturn(Optional.of(User.create(EMAIL, UserType.COMPANY)));
        assertRejected();
    }

    @Test
    void abortsOnDeliveryFailureWithoutDisclosingMessage() {
        when(users.save(any())).thenReturn(User.create(EMAIL, UserType.PLATFORM));
        doThrow(new IllegalStateException("sensitive message")).when(invitations).resend(any());
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var activation = new AccountActivationProperties(Duration.ofHours(1), "mail@example.test", "https://example.test");
            var runner = new ProductionPlatformOwnerBootstrap(environment, factory.getValidator(), activation,
                    jdbc, users, roles, audit, invitations);
            assertThatThrownBy(() -> runner.run(null)).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("SMTP").hasMessageNotContaining("sensitive").hasNoCause();
        }
    }

    private void assertRejected() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var activation = new AccountActivationProperties(Duration.ofHours(1), "mail@example.test", "https://example.test");
            var runner = new ProductionPlatformOwnerBootstrap(environment, factory.getValidator(), activation,
                    jdbc, users, roles, audit, invitations);
            assertThatThrownBy(() -> runner.run(null)).isInstanceOf(IllegalStateException.class);
            verifyNoInteractions(roles, audit, invitations);
        }
    }
}

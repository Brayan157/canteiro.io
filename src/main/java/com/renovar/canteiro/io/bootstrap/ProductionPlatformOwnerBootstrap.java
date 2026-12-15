package com.renovar.canteiro.io.bootstrap;

import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.identity.application.AccountActivationProperties;
import com.renovar.canteiro.io.identity.application.ResendAccountActivationCommand;
import com.renovar.canteiro.io.identity.application.ResendAccountActivationService;
import com.renovar.canteiro.io.identity.domain.PlatformUser;
import com.renovar.canteiro.io.identity.domain.PlatformUserRepository;
import com.renovar.canteiro.io.identity.domain.PlatformUserRole;
import com.renovar.canteiro.io.identity.domain.User;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import com.renovar.canteiro.io.identity.domain.UserType;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.util.Map;

@Component
@Profile("prod")
@ConditionalOnProperty(prefix = "bootstrap.owner", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
public class ProductionPlatformOwnerBootstrap implements ApplicationRunner {

    private final Environment environment;
    private final Validator validator;
    private final AccountActivationProperties activation;
    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private final PlatformUserRepository platformUsers;
    private final AuditEventRecorder audit;
    private final ResendAccountActivationService invitations;

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        String email = environment.getProperty("bootstrap.owner.email", "").strip();
        if (!validator.validate(new Recipient(email)).isEmpty()) {
            throw new IllegalStateException("Configure um endereço válido em bootstrap.owner.email.");
        }
        // Serialize the empty-table case across replicas, including competing role inserts.
        jdbc.execute("LOCK TABLE platform_user IN SHARE ROW EXCLUSIVE MODE");
        var owners = jdbc.queryForList("""
                SELECT u.email FROM platform_user p JOIN app_user u ON u.id = p.user_id
                WHERE p.global_role = 'PLATFORM_OWNER'
                """, String.class);
        if (owners.size() == 1 && owners.getFirst().equalsIgnoreCase(email)) {
            return;
        }
        if (!owners.isEmpty() || users.findByEmail(email).isPresent()) {
            throw new IllegalStateException("Já existe um proprietário ou o endereço está em uso. Bootstrap recusado.");
        }
        URI link = URI.create(activation.frontendActivationUrl());
        if (!"https".equalsIgnoreCase(link.getScheme()) || link.getHost() == null || link.getUserInfo() != null
                || !activation.tokenTtl().isPositive()) {
            throw new IllegalStateException("A ativação exige URL HTTPS válida e prazo positivo.");
        }

        User owner = users.save(User.create(email, UserType.PLATFORM));
        platformUsers.save(PlatformUser.create(owner.getId(), PlatformUserRole.PLATFORM_OWNER));
        audit.recordSystemAction(null, AuditModule.PLATFORM, AuditAction.CREATE, "PlatformOwner", owner.getId(),
                null, Map.of("role", PlatformUserRole.PLATFORM_OWNER.name(), "status", owner.getStatus().name()),
                Map.of("origin", "production-owner-bootstrap"));
        try {
            invitations.resend(new ResendAccountActivationCommand(email));
        } catch (RuntimeException failure) {
            // SMTP exceptions may contain the recipient or message contents.
            throw new IllegalStateException("Falha ao emitir convite do proprietário. Verifique a configuração de ativação e SMTP.");
        }
    }

    private record Recipient(@NotBlank @Email @Size(max = 255) String email) {}
}

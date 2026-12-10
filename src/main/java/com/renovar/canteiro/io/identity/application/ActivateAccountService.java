package com.renovar.canteiro.io.identity.application;

import com.renovar.canteiro.io.identity.domain.AccountActivationToken;
import com.renovar.canteiro.io.identity.domain.AccountActivationTokenRepository;
import com.renovar.canteiro.io.identity.domain.User;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionTrialService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

@Service
@RequiredArgsConstructor
public class ActivateAccountService {

    private final UserRepository userRepository;
    private final AccountActivationTokenRepository accountActivationTokenRepository;
    private final PasswordHasher passwordHasher;
    private final ActivationTokenHasher activationTokenHasher;
    private final SubscriptionTrialService subscriptionTrialService;
    private final Clock clock;
    private final com.renovar.canteiro.io.governance.application.SecurityAuditRecorder securityAudit;

    @Transactional
    public void activate(ActivateAccountCommand command) {
        String tokenHash = activationTokenHasher.hash(command.activationToken());
        AccountActivationToken accountActivationToken = accountActivationTokenRepository.findByTokenHash(tokenHash)
                .orElseThrow(() -> new IllegalArgumentException("Link de ativação inválido."));

        User user = userRepository.findById(accountActivationToken.getUserId())
                .orElseThrow(() -> new IllegalStateException("O usuário deste link de ativação não existe."));
        String passwordHash = passwordHasher.hash(command.password());
        accountActivationToken.consume(clock.instant());
        user.activate(passwordHash, clock.instant());

        userRepository.save(user);
        accountActivationTokenRepository.save(accountActivationToken);
        subscriptionTrialService.startTrialForCompanyUser(user.getId());
        securityAudit.recordForUser(user.getId(), com.renovar.canteiro.io.governance.domain.AuditAction.ACTIVATE, java.util.Map.of());
    }
}

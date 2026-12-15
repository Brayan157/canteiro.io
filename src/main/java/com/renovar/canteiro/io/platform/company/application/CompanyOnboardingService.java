package com.renovar.canteiro.io.platform.company.application;

import com.renovar.canteiro.io.access.application.InitialCompanyOwnerAccess;
import com.renovar.canteiro.io.access.application.InitialCompanyOwnerAccessProvisioner;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.identity.application.AccountActivationEmailSender;
import com.renovar.canteiro.io.identity.application.AccountActivationProperties;
import com.renovar.canteiro.io.identity.application.ActivationTokenGenerator;
import com.renovar.canteiro.io.identity.application.ActivationTokenHasher;
import com.renovar.canteiro.io.identity.domain.AccountActivationToken;
import com.renovar.canteiro.io.identity.domain.AccountActivationTokenRepository;
import com.renovar.canteiro.io.identity.domain.CompanyUser;
import com.renovar.canteiro.io.identity.domain.CompanyUserRepository;
import com.renovar.canteiro.io.identity.domain.User;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import com.renovar.canteiro.io.identity.domain.UserType;
import com.renovar.canteiro.io.platform.catalog.application.CatalogPricingService;
import com.renovar.canteiro.io.platform.catalog.domain.CatalogPriceQuote;
import com.renovar.canteiro.io.platform.company.domain.Company;
import com.renovar.canteiro.io.platform.company.domain.CompanyOnboardingPlanSelection;
import com.renovar.canteiro.io.platform.company.domain.CompanyOnboardingPlanSelectionRepository;
import com.renovar.canteiro.io.platform.company.domain.CompanyRepository;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionSnapshotService;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class CompanyOnboardingService {

    private final CompanyRepository companyRepository;
    private final UserRepository userRepository;
    private final CompanyUserRepository companyUserRepository;
    private final CompanyOnboardingPlanSelectionRepository selectionRepository;
    private final CatalogPricingService catalogPricingService;
    private final AccountActivationTokenRepository accountActivationTokenRepository;
    private final ActivationTokenGenerator activationTokenGenerator;
    private final ActivationTokenHasher activationTokenHasher;
    private final AccountActivationEmailSender accountActivationEmailSender;
    private final AccountActivationProperties accountActivationProperties;
    private final InitialCompanyOwnerAccessProvisioner initialCompanyOwnerAccessProvisioner;
    private final SubscriptionSnapshotService subscriptionSnapshotService;
    private final AuditEventRecorder auditEventRecorder;
    private final Clock clock;

    @Transactional
    public CompanyOnboardingResult onboard(CompanyOnboardingCommand command) {
        String ownerEmail = command.ownerEmail().trim();
        String document = command.document().trim();
        String companyEmail = command.email().trim();
        if (userRepository.findByEmail(ownerEmail).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, "Este e-mail já está em uso");
        }
        if (companyRepository.findByDocument(document).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, "Já existe uma empresa com esse CNPJ.");
        }
        if (companyRepository.findByEmail(companyEmail).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, "Este e-mail de empresa já está em uso.");
        }

        LocalDate pricingDate = LocalDate.now(clock);
        CatalogPriceQuote priceQuote;
        try {
            priceQuote = catalogPricingService.quote(command.planIds(), pricingDate);
        } catch (IllegalArgumentException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BUSINESS_RULE_VIOLATION, exception.getMessage());
        }

        if (command.expectedAmount() != null && priceQuote.amount().compareTo(command.expectedAmount()) != 0) {
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.ONBOARDING_PRICE_CHANGED,
                    "O preço mudou. Revise o novo valor antes de confirmar o cadastro.");
        }

        Company company = companyRepository.save(Company.create(
                command.corporateName().trim(), command.tradeName(), document, companyEmail,
                command.phone(), command.address(), command.logo()
        ));
        User owner = userRepository.save(User.create(ownerEmail, UserType.COMPANY));
        companyUserRepository.save(CompanyUser.createInitialOwner(owner.getId(), company.getId()));
        InitialCompanyOwnerAccess initialOwnerAccess = initialCompanyOwnerAccessProvisioner.provision(
                company.getId(), owner.getId()
        );

        Instant selectedAt = clock.instant();
        List<java.util.UUID> selectedPlanIds = priceQuote.planIds().stream().sorted().toList();
        selectedPlanIds.forEach(planId -> selectionRepository.save(
                CompanyOnboardingPlanSelection.create(company.getId(), planId, selectedAt)
        ));
        subscriptionSnapshotService.createInitialSubscription(company.getId(), priceQuote);
        createActivationAndSendEmail(owner);
        auditEventRecorder.recordInitialCompanyOnboarding(company.getId(), owner.getId(), Map.of(
                "document", company.getDocument(),
                "ownerEmail", owner.getEmail(),
                "selectedPlanIds", selectedPlanIds,
                "quotedAmount", priceQuote.amount(),
                "pricingSource", priceQuote.source().name(),
                "planBundleId", priceQuote.planBundleId() == null ? "" : priceQuote.planBundleId().toString(),
                "initialOwnerRoleId", initialOwnerAccess.roleId().toString(),
                "initialOwnerRoleName", initialOwnerAccess.roleName(),
                "initialOwnerPermissionCodes", initialOwnerAccess.permissionCodes()
        ));
        return new CompanyOnboardingResult(company.getId(), owner.getId(), owner.getEmail(), selectedPlanIds, priceQuote);
    }

    private void createActivationAndSendEmail(User user) {
        String rawActivationToken = activationTokenGenerator.generate();
        Instant expiresAt = clock.instant().plus(accountActivationProperties.tokenTtl());
        accountActivationTokenRepository.save(AccountActivationToken.create(
                user.getId(), activationTokenHasher.hash(rawActivationToken), expiresAt
        ));
        sendAfterCommit(user.getEmail(), rawActivationToken, expiresAt);
    }

    /**
     * SMTP must not hold the onboarding transaction open: a slow mail server would keep the request
     * waiting while the company is already provisioned. The invitation is sent once the data is
     * committed; if delivery fails, the owner can use the existing resend-activation flow.
     */
    private void sendAfterCommit(String email, String rawActivationToken, Instant expiresAt) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            accountActivationEmailSender.send(email, rawActivationToken, expiresAt);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    accountActivationEmailSender.send(email, rawActivationToken, expiresAt);
                } catch (RuntimeException exception) {
                    log.warn("Company onboarding committed, but the activation email could not be sent", exception);
                }
            }
        });
    }
}

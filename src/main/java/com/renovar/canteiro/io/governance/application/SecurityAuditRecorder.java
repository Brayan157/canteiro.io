package com.renovar.canteiro.io.governance.application;

import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.identity.domain.CompanyUserRepository;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Registra na auditoria da empresa os eventos de acesso: entrada, saída, senha errada, bloqueio por tentativas,
 * ativação de conta e ações negadas por falta de permissão.
 *
 * <p>Grava em transação própria: o registro sobrevive mesmo quando a operação original falha (senha errada, 403),
 * e uma falha ao gravar nunca derruba o login nem a resposta ao usuário. Contas sem vínculo com empresa (plataforma)
 * ou e-mails inexistentes não geram evento, pois não há empresa a quem o registro pertença.</p>
 */
@Service
public class SecurityAuditRecorder {

    private static final Logger LOGGER = LoggerFactory.getLogger(SecurityAuditRecorder.class);

    private final AuditEventRecorder recorder;
    private final CompanyUserRepository memberships;
    private final TenantContextHolder tenants;
    private final TransactionTemplate ownTransaction;
    private final com.renovar.canteiro.io.identity.domain.UserRepository users;
    // Falhas de login são gravadas fora da thread da requisição: o tempo de resposta não pode revelar se o e-mail existe.
    private final java.util.concurrent.Executor background = java.util.concurrent.Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "security-audit");
        thread.setDaemon(true);
        return thread;
    });

    public SecurityAuditRecorder(AuditEventRecorder recorder, CompanyUserRepository memberships, TenantContextHolder tenants,
                                 PlatformTransactionManager transactionManager, com.renovar.canteiro.io.identity.domain.UserRepository users) {
        this.users = users;
        this.recorder = recorder;
        this.memberships = memberships;
        this.tenants = tenants;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public void recordForUser(UUID userId, AuditAction action, Map<String, Object> metadata) {
        if (userId == null) return;
        safely(() -> memberships.findByUserId(userId).ifPresent(membership ->
                recorder.recordSecurityEvent(membership.getCompanyId(), userId, action, metadata)));
    }

    public void recordLoginFailureAsync(String email, String reason, String remoteAddress) {
        background.execute(() -> users.findByEmail(email).ifPresent(user -> recordForUser(user.getId(), AuditAction.LOGIN_FAILED,
                Map.of("reason", reason, "ip", String.valueOf(remoteAddress)))));
    }

    /** Ação recusada por permissão, para o usuário autenticado da requisição atual. */
    public void recordAccessDenied(String method, String path) {
        tenants.currentTenant().ifPresent(tenant -> {
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("method", method);
            metadata.put("path", path == null || path.length() <= 200 ? path : path.substring(0, 200));
            safely(() -> recorder.recordSecurityEvent(tenant.companyId(), tenant.userId(), AuditAction.ACCESS_DENIED, metadata));
        });
    }

    private void safely(Runnable action) {
        try {
            ownTransaction.executeWithoutResult(status -> action.run());
        } catch (RuntimeException failure) {
            LOGGER.warn("Não foi possível registrar o evento de acesso na auditoria.", failure);
        }
    }
}

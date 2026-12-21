package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class LicenseService {
    private final JdbcTemplate jdbc;
    private final SubscriptionBillingService billing;
    private final TenantContextHolder tenants;
    private final AccessAuthorizationService authorization;
    private final AuditEventRecorder audits;

    public record PlanLicense(UUID planId, Integer userLimit) {}
    public record Usage(long usedUsers, Integer userLimit, boolean customized) {}

    public List<PlanLicense> plans(boolean all) {
        if (all) billing.requirePlatformOwner();
        return jdbc.query("select id,user_limit from plan where active or ? order by code",
                (rs, row) -> new PlanLicense(rs.getObject(1, UUID.class), rs.getObject(2, Integer.class)), all);
    }

    public Usage current() {
        UUID company = tenants.requireCurrentTenant().companyId();
        authorization.requirePermission(AccessModule.COMPANY, AccessAction.READ);
        return usage(company);
    }

    public Usage company(UUID company) {
        billing.requirePlatformOwner();
        return usage(company);
    }

    private Usage usage(UUID company) {
        return jdbc.query("select used_users,user_limit,customized from company_licenses where company_id=?",
                (rs, row) -> new Usage(rs.getLong(1), rs.getObject(2, Integer.class), rs.getBoolean(3)), company)
                .stream().findFirst().orElseThrow(LicenseService::missing);
    }

    @Transactional
    public PlanLicense setPlan(UUID id, Integer limit, String reason) {
        billing.requirePlatformOwner();
        String before = jdbc.query("select coalesce(user_limit::text,'unlimited') from plan where id=? for update",
                (rs, row) -> rs.getString(1), id).stream().findFirst().orElseThrow(LicenseService::missing);
        jdbc.update("update plan set user_limit=?,updated_at=now() where id=?", limit, id);
        audits.recordPlatformAction(null, AuditModule.PLATFORM, AuditAction.UPDATE, "PlanLicense", id,
                Map.of("userLimit", before), Map.of("userLimit", label(limit)), Map.of("reason", reason));
        return new PlanLicense(id, limit);
    }

    @Transactional
    public Usage customize(UUID company, Integer limit, boolean custom, String reason) {
        billing.requirePlatformOwner();
        jdbc.queryForList("select id from company where id=? for no key update", company);
        Usage before = usage(company);
        int changed = jdbc.update("""
                update subscription_courtesy set custom_licenses=?, user_limit=?
                where company_id=? and ended_at is null and id=(
                    select courtesy_id from company_licenses where company_id=?)
                """, custom, custom ? limit : null, company, company);
        if (changed != 1) {
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION,
                    "A personalização exige uma cortesia ativa.", List.of(), "COURTESY_NOT_ACTIVE");
        }
        Usage after = usage(company);
        if (after.userLimit() != null && after.usedUsers() > after.userLimit()) {
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Desative usuários antes de reduzir o limite.", List.of(), "USER_LIMIT_REACHED");
        }
        audits.recordPlatformAction(company, AuditModule.PLATFORM, AuditAction.UPDATE, "CourtesyLicense", company,
                Map.of("userLimit", label(before.userLimit()), "customized", before.customized()),
                Map.of("userLimit", label(after.userLimit()), "customized", after.customized()), Map.of("reason", reason));
        return after;
    }

    private static String label(Integer value) {
        return value == null ? "unlimited" : value.toString();
    }

    private static ApiException missing() {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND, "Plano ou assinatura não encontrado.");
    }
}

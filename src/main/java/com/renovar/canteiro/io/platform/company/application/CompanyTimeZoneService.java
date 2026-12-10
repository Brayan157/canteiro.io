package com.renovar.canteiro.io.platform.company.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.shared.api.error.FieldViolation;
import com.renovar.canteiro.io.shared.domain.BusinessCalendar;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Fuso horário da empresa: define o "hoje" de todas as regras de data (NF, recebimento, medição, aceite).
 * Só aceita fusos IANA do tipo Região/Cidade, para evitar deslocamentos fixos que ignoram horário de verão.
 */
@Service
@RequiredArgsConstructor
public class CompanyTimeZoneService {

    private final JdbcTemplate jdbc;
    private final TenantContextHolder tenantContextHolder;
    private final AccessAuthorizationService accessAuthorizationService;
    private final AuditEventRecorder auditEventRecorder;
    private final BusinessCalendar businessCalendar;

    public record CompanyTimeZone(String timeZone, LocalDate today) { }

    @Transactional(readOnly = true)
    public CompanyTimeZone current() {
        UUID companyId = tenantContextHolder.requireCurrentTenant().companyId();
        return new CompanyTimeZone(businessCalendar.zone(companyId).getId(), businessCalendar.today(companyId));
    }

    @Transactional
    public CompanyTimeZone change(String requested) {
        accessAuthorizationService.requirePermission(AccessModule.COMPANY, AccessAction.UPDATE_DIRECT);
        UUID companyId = tenantContextHolder.requireCurrentTenant().companyId();
        ZoneId zone = parse(requested);
        String before = businessCalendar.zone(companyId).getId();
        if (!before.equals(zone.getId())) {
            jdbc.update("update company set time_zone=?, updated_at=now() where id=?", zone.getId(), companyId);
            auditEventRecorder.recordDirectAction(AuditModule.COMPANY, AuditAction.UPDATE, "Company", companyId,
                    Map.of("timeZone", before), Map.of("timeZone", zone.getId()), Map.of("origin", "time_zone"));
        }
        return new CompanyTimeZone(zone.getId(), businessCalendar.today(companyId));
    }

    private static ZoneId parse(String requested) {
        String value = requested == null ? "" : requested.trim();
        try {
            if (value.matches("[A-Za-z_]+(/[A-Za-z0-9_+\\-]+)+") && ZoneId.getAvailableZoneIds().contains(value)) {
                return ZoneId.of(value);
            }
        } catch (DateTimeException ignored) {
            // cai na mensagem abaixo
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                "Informe um fuso horário válido, como America/Sao_Paulo.",
                List.of(new FieldViolation("timeZone", "Fuso horário inválido.")), "INVALID_TIME_ZONE");
    }
}

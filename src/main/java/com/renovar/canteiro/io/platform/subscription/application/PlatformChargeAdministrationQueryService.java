package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.identity.domain.PlatformUserRole;
import com.renovar.canteiro.io.platform.company.domain.CompanyRepository;
import com.renovar.canteiro.io.platform.subscription.api.response.PlatformChargeSummaryResponse;
import com.renovar.canteiro.io.platform.subscription.api.response.PlatformChargeSummaryResponse.ChargeCompanyResponse;
import com.renovar.canteiro.io.platform.subscription.api.response.PlatformChargeNoticeResponse;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformCharge;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeNoticeRepository;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeRepository;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeStatus;
import com.renovar.canteiro.io.platform.support.application.PlatformOperatorContextHolder;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PlatformChargeAdministrationQueryService {

    private final PlatformOperatorContextHolder operatorContext;
    private final PlatformChargeRepository charges;
    private final PlatformChargeNoticeRepository notices;
    private final CompanyRepository companies;
    private final CompanySubscriptionAccessService subscriptionAccess;
    private final Clock clock;

    public Page<PlatformChargeSummaryResponse> list(UUID companyId, PlatformChargeStatus status, Pageable pageable) {
        requireOwner();
        LocalDate today = LocalDate.now(clock);
        Sort.Order dueDateOrder = pageable.getSort().getOrderFor("dueDate");
        Sort sort = Sort.by(dueDateOrder == null ? Sort.Order.desc("dueDate") : dueDateOrder)
                .and(Sort.by("id"));
        return charges.findForAdministration(
                companyId, status, today, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), sort)
        ).map(charge -> toResponse(charge, today));
    }

    public PlatformChargeSummaryResponse detail(UUID chargeId) {
        requireOwner();
        return toResponse(requireCharge(chargeId), LocalDate.now(clock));
    }

    public List<PlatformChargeNoticeResponse> listNotices(UUID chargeId) {
        requireOwner();
        requireCharge(chargeId);
        return notices.findByChargeId(chargeId).stream()
                .map(notice -> new PlatformChargeNoticeResponse(
                        notice.getId(), notice.getNoticeType(), notice.getOccurredOn(), notice.getStatus(),
                        notice.getDeliveryAttempts(), notice.getLastAttemptAt(), notice.getDeliveredAt()
                ))
                .toList();
    }

    private PlatformCharge requireCharge(UUID chargeId) {
        return charges.findById(chargeId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND, "Cobrança da plataforma não encontrada."));
    }

    private PlatformChargeSummaryResponse toResponse(PlatformCharge charge, LocalDate today) {
        var company = companies.findById(charge.getCompanyId()).orElseThrow();
        var status = charge.isOverdueOn(today) ? PlatformChargeStatus.OVERDUE : charge.getStatus();
        return new PlatformChargeSummaryResponse(
                charge.getId(), charge.getSubscriptionId(),
                new ChargeCompanyResponse(company.getId(), company.getCorporateName(), company.getTradeName()),
                charge.getAmount().toPlainString(), "BRL", charge.getDueDate(), status,
                status == PlatformChargeStatus.CONFIRMED ? charge.getLastGatewayEventAt() : null,
                subscriptionAccess.resolveAccessLevel(company.getId())
        );
    }

    private void requireOwner() {
        if (operatorContext.currentOperator().filter(
                operator -> operator.globalRole() == PlatformUserRole.PLATFORM_OWNER
        ).isEmpty()) {
            throw new AccessDeniedException("É preciso ser dono da plataforma.");
        }
    }
}

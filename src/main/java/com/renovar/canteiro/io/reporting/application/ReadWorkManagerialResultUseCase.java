package com.renovar.canteiro.io.reporting.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.reporting.domain.WorkManagerialResultRepository;
import com.renovar.canteiro.io.reporting.domain.WorkManagerialResultRepository.Fact;
import com.renovar.canteiro.io.reporting.domain.WorkManagerialResultRepository.Kind;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.shared.domain.CurrencyCode;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import com.renovar.canteiro.io.workforce.domain.WorkOperation;
import com.renovar.canteiro.io.workforce.domain.WorkforceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class ReadWorkManagerialResultUseCase {
    private static final Pattern REFERENCE_RATE = Pattern.compile("[0-9]{1,13}(?:[.][0-9]{1,2})?");
    private final TenantContextHolder tenants;
    private final AccessAuthorizationService authorization;
    private final WorkforceRepository workforce;
    private final WorkManagerialResultRepository source;
    private final Clock clock;
    private final com.renovar.canteiro.io.shared.domain.BusinessCalendar calendar;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Result read(UUID work, UUID contract, UUID service, CurrencyCode currency, LocalDate from, LocalDate to,
                       String referenceHourlyRate) {
        var tenant = tenants.requireCurrentTenant();
        Instant asOf = clock.instant();
        if (!workforce.hasGrant(tenant.companyId(), work, tenant.userId(), WorkOperation.READ_FINANCIAL, asOf)) {
            throw new TenantResourceNotFoundException("Work");
        }
        authorization.requirePermission(AccessModule.WORKS, AccessAction.READ);
        authorization.requirePermission(AccessModule.REPORTING, AccessAction.READ);
        boolean payables = canRead(AccessModule.PAYABLES);
        boolean projected = payables && canRead(AccessModule.BILLING) && canRead(AccessModule.INVOICES);
        boolean cash = payables && canRead(AccessModule.RECEIVABLES);
        if (!projected && !cash) {
            throw new AccessDeniedException("O resultado gerencial exige permissão de leitura das áreas financeiras da visão.");
        }
        if (from != null && from.isAfter(to) || to.isAfter(calendar.dateOf(tenant.companyId(), asOf)) || service != null && contract == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_FILTER,
                    "Informe um período em ordem, até a data de hoje no fuso da empresa, e o contrato ao escolher um serviço.");
        }
        UUID company = tenant.companyId();
        if (contract != null && !source.containsTarget(company, work, contract, service)) {
            throw new TenantResourceNotFoundException(service == null ? "Contract" : "Contract service");
        }
        boolean diary = canRead(AccessModule.WORK_DIARY)
                && workforce.hasGrant(company, work, tenant.userId(), WorkOperation.READ, asOf);
        BigDecimal rate = parseRate(referenceHourlyRate);
        LocalDate periodStart = from == null ? source.periodStart(company, work, currency, to, projected, cash, diary) : from;
        LaborBasis labor = new LaborBasis(false, false, false, null);
        var root = new Scope(null, null);
        if (projected) {
            for (Fact fact : source.projected(company, work, currency, periodStart, to)) {
                root.atEachLevel(fact.contractId(), fact.serviceId(), scope -> scope.projected.add(fact));
            }
        }
        if (cash) {
            for (Fact fact : source.recordedCash(company, work, currency, periodStart, to)) {
                root.atEachLevel(fact.contractId(), fact.serviceId(), scope -> scope.cash.add(fact));
            }
        }
        if (diary) {
            var days = source.diaryDays(company, work, periodStart, to);
            long expectedDays = ChronoUnit.DAYS.between(periodStart, to) + 1;
            labor = new LaborBasis(true, days.closed() == expectedDays, days.withoutExecution() == expectedDays, rate);
            for (var time : source.laborMinutes(company, work, currency, periodStart, to)) {
                root.atEachLevel(time.contractId(), time.serviceId(), scope -> {
                    scope.minutes += time.minutes();
                    if (Objects.equals(scope.contract, time.contractId()) && Objects.equals(scope.service, time.serviceId())) {
                        scope.directMinutes += time.minutes();
                    }
                });
            }
        }
        Scope selected = root;
        if (contract != null) {
            selected = root.children.getOrDefault(contract, new Scope(contract, null));
            if (service != null) {
                selected = selected.children.getOrDefault(service, new Scope(contract, service));
            }
        }
        Detail detail = selected.detail(projected, cash, labor,
                hasParentFacts(root, contract, service, true), hasParentFacts(root, contract, service, false));
        return new Result(work, contract, service, currency, periodStart, to, asOf, detail);
    }

    private boolean canRead(AccessModule module) {
        return authorization.hasPermission(module, AccessAction.READ);
    }

    private static BigDecimal parseRate(String rate) {
        if (rate == null) {
            return null;
        }
        if (REFERENCE_RATE.matcher(rate).matches()) {
            BigDecimal value = new BigDecimal(rate);
            if (value.signum() > 0) {
                return value;
            }
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_FILTER, "Use a positive decimal for referenceHourlyRate.");
    }

    private static boolean hasParentFacts(Scope root, UUID contract, UUID service, boolean projected) {
        if (contract == null) {
            return false;
        }
        Scope parentContract = root.children.get(contract);
        return root.hasDirectFacts(projected) || service != null && parentContract != null && parentContract.hasDirectFacts(projected);
    }

    private static View summarize(List<Fact> attributed, Scope scope, boolean projected, boolean parentResidue) {
        var reasons = new ArrayList<CoverageReason>();
        if (parentResidue) {
            reasons.add(CoverageReason.PARENT_LEVEL_FACTS);
        }
        if (attributed.stream().anyMatch(fact -> fact.kind() == Kind.UNCERTAIN_EXPENSE)) {
            reasons.add(CoverageReason.UNRECONCILED_RENEGOTIATION);
        }
        var income = amount(attributed, projected ? Kind.BILLED : Kind.RECEIVED);
        var expense = amount(attributed, projected ? Kind.WORK_EXPENSE : Kind.PAID);
        var tax = projected ? amount(attributed, Kind.TAX) : null;
        var netAttributed = income.subtract(expense).subtract(tax == null ? BigDecimal.ZERO : tax);
        var total = reasons.isEmpty() ? netAttributed : null;
        BigDecimal margin = projected && total != null && income.signum() > 0
                ? total.movePointRight(2).divide(income, 2, RoundingMode.HALF_UP) : null;
        var directlyAssigned = attributed.stream().filter(scope::isDirect).toList();
        return new View(reasons.isEmpty() ? Coverage.RECORDED : Coverage.PARTIAL, reasons,
                attributed.stream().anyMatch(fact -> fact.kind().contributesToResult()),
                projected ? amount(attributed, Kind.WITHHELD_TAX) : null,
                projected ? amount(attributed, Kind.INFORMATIONAL_TAX) : null,
                income, expense, tax, netAttributed, total, margin,
                amount(directlyAssigned, projected ? Kind.BILLED : Kind.RECEIVED),
                amount(directlyAssigned, projected ? Kind.WORK_EXPENSE : Kind.PAID),
                projected ? amount(directlyAssigned, Kind.TAX) : null);
    }

    private static BigDecimal amount(List<Fact> facts, Kind kind) {
        return facts.stream().filter(fact -> fact.kind() == kind).map(Fact::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public enum Coverage { RECORDED, PARTIAL, NO_PERMISSION }

    public enum CoverageReason { PARENT_LEVEL_FACTS, UNRECONCILED_RENEGOTIATION }

    public enum TimeCoverage { RECORDED, PARTIAL, NO_RECORDS, NO_PERMISSION }

    public enum EstimateCoverage { REFERENCE_RATE, PARTIAL, NO_APPROVED_RATE, NO_RECORDS, NO_PERMISSION }

    public record Labor(TimeCoverage timeCoverage, Long personMinutes, Long directPersonMinutes,
                        EstimateCoverage estimateCoverage, BigDecimal referenceHourlyRate,
                        BigDecimal estimatedCost, BigDecimal directEstimatedCost) { }

    private record LaborBasis(boolean permitted, boolean periodClosed, boolean noExecution, BigDecimal rate) {
        private BigDecimal estimate(long minutes) {
            return rate == null ? null
                    : rate.multiply(BigDecimal.valueOf(minutes)).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP);
        }
    }

    public record View(Coverage coverage, List<CoverageReason> reasons, Boolean hasFacts,
                       BigDecimal withheldTax, BigDecimal informationalTax, BigDecimal income, BigDecimal expense,
                       BigDecimal tax, BigDecimal attributedResult, BigDecimal result, BigDecimal margin,
                       BigDecimal directIncome, BigDecimal directExpense, BigDecimal directTax) {
        static View noPermission() {
            return new View(Coverage.NO_PERMISSION, List.of(), null, null, null,
                    null, null, null, null, null, null, null, null, null);
        }
    }

    public record Detail(UUID contractId, UUID serviceId, View projected, View recordedCash, Labor labor,
                         List<Detail> children) { }

    public record Result(UUID workId, UUID contractId, UUID serviceId, CurrencyCode currency, LocalDate from, LocalDate to,
                         Instant calculatedAt, Detail detail) { }

    private static final class Scope {
        private final UUID contract;
        private final UUID service;
        private final Map<UUID, Scope> children = new TreeMap<>();
        private final List<Fact> projected = new ArrayList<>();
        private final List<Fact> cash = new ArrayList<>();
        private long minutes;
        private long directMinutes;

        private Scope(UUID contract, UUID service) {
            this.contract = contract;
            this.service = service;
        }

        private void atEachLevel(UUID contractId, UUID serviceId, Consumer<Scope> action) {
            action.accept(this);
            if (contract == null && contractId != null) {
                children.computeIfAbsent(contractId, id -> new Scope(id, null)).atEachLevel(contractId, serviceId, action);
            } else if (contract != null && service == null && serviceId != null) {
                children.computeIfAbsent(serviceId, id -> new Scope(contract, id)).atEachLevel(contractId, serviceId, action);
            }
        }

        private boolean isDirect(Fact fact) {
            return Objects.equals(contract, fact.contractId()) && Objects.equals(service, fact.serviceId());
        }

        private boolean hasDirectFacts(boolean forecast) {
            return (forecast ? projected : cash).stream()
                    .anyMatch(fact -> this.isDirect(fact) && fact.kind().contributesToResult());
        }

        private Detail detail(boolean forecast, boolean recorded, LaborBasis laborBasis, boolean parentForecast, boolean parentCash) {
            View forecastView = forecast ? summarize(projected, this, true, parentForecast) : View.noPermission();
            View cashView = recorded ? summarize(cash, this, false, parentCash) : View.noPermission();
            boolean childParentForecast = parentForecast || hasDirectFacts(true);
            boolean childParentCash = parentCash || hasDirectFacts(false);
            return new Detail(contract, service, forecastView, cashView, labor(laborBasis), children.values().stream()
                    .map(child -> child.detail(forecast, recorded, laborBasis, childParentForecast, childParentCash)).toList());
        }

        private Labor labor(LaborBasis basis) {
            if (!basis.permitted()) {
                return new Labor(TimeCoverage.NO_PERMISSION, null, null, EstimateCoverage.NO_PERMISSION, null, null, null);
            }
            if (minutes == 0 && !basis.noExecution()) {
                return new Labor(TimeCoverage.NO_RECORDS, null, null, EstimateCoverage.NO_RECORDS, basis.rate(), null, null);
            }
            TimeCoverage time = basis.periodClosed() ? TimeCoverage.RECORDED : TimeCoverage.PARTIAL;
            EstimateCoverage estimate = basis.rate() == null ? EstimateCoverage.NO_APPROVED_RATE
                    : basis.periodClosed() ? EstimateCoverage.REFERENCE_RATE : EstimateCoverage.PARTIAL;
            return new Labor(time, minutes, directMinutes, estimate, basis.rate(),
                    basis.estimate(minutes), basis.estimate(directMinutes));
        }
    }
}

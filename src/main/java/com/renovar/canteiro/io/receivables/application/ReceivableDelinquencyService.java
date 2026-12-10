package com.renovar.canteiro.io.receivables.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.receivables.domain.ReceivableRepository;
import com.renovar.canteiro.io.receivables.domain.ReceivableRepository.OverdueBalance;
import com.renovar.canteiro.io.shared.domain.BusinessCalendar;
import com.renovar.canteiro.io.shared.domain.CurrencyCode;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Quem está devendo, há quantos dias e quanto: por cliente pagador, com as obras e os títulos vencidos. */
@Service
@RequiredArgsConstructor
public class ReceivableDelinquencyService {
    static final int MAX_TITLES_PER_DEBTOR = 50;
    private final TenantContextHolder tenants;
    private final AccessAuthorizationService authorization;
    private final ReceivableRepository receivables;
    private final BusinessCalendar calendar;

    public record Aging(BigDecimal upTo30, BigDecimal from31To60, BigDecimal from61To90, BigDecimal over90) {
        static Aging empty() { return new Aging(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO); }
        Aging plus(long days, BigDecimal amount) {
            if (days <= 30) return new Aging(upTo30.add(amount), from31To60, from61To90, over90);
            if (days <= 60) return new Aging(upTo30, from31To60.add(amount), from61To90, over90);
            if (days <= 90) return new Aging(upTo30, from31To60, from61To90.add(amount), over90);
            return new Aging(upTo30, from31To60, from61To90, over90.add(amount));
        }
    }

    public record Title(UUID receivableId, String reference, UUID contractId, String contractName, UUID workId, String workName,
                        LocalDate dueOn, long daysOverdue, BigDecimal outstandingAmount) { }

    public record Work(UUID workId, String workName, int titles, BigDecimal outstandingAmount) { }

    public record Debtor(UUID payerCustomerId, String payerName, CurrencyCode currency, int titles, BigDecimal outstandingAmount,
                         LocalDate oldestDueOn, long maxDaysOverdue, Aging aging, List<Work> works, List<Title> items, boolean itemsTruncated) { }

    public record Total(CurrencyCode currency, int debtors, int titles, BigDecimal outstandingAmount, Aging aging) { }

    public record Report(LocalDate asOf, List<Total> totals, List<Debtor> debtors) { }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Report report() {
        UUID company = tenants.requireCurrentTenant().companyId();
        authorization.requirePermission(AccessModule.RECEIVABLES, AccessAction.READ);
        LocalDate today = calendar.today(company);
        Map<String, Builder> debtors = new LinkedHashMap<>();
        receivables.scanOverdueBalances(company, today, balance -> debtors
                .computeIfAbsent(balance.payerCustomerId() + "|" + balance.currency(), ignored -> new Builder(balance))
                .add(balance, ChronoUnit.DAYS.between(balance.dueOn(), today)));
        List<Debtor> result = debtors.values().stream().map(Builder::build)
                .sorted(Comparator.comparing(Debtor::maxDaysOverdue).reversed().thenComparing(Debtor::outstandingAmount, Comparator.reverseOrder())
                        .thenComparing(Debtor::payerName))
                .toList();
        Map<CurrencyCode, Total> totals = new LinkedHashMap<>();
        for (Debtor debtor : result) {
            totals.merge(debtor.currency(), new Total(debtor.currency(), 1, debtor.titles(), debtor.outstandingAmount(), debtor.aging()),
                    (a, b) -> new Total(a.currency(), a.debtors() + 1, a.titles() + b.titles(), a.outstandingAmount().add(b.outstandingAmount()),
                            new Aging(a.aging().upTo30().add(b.aging().upTo30()), a.aging().from31To60().add(b.aging().from31To60()),
                                    a.aging().from61To90().add(b.aging().from61To90()), a.aging().over90().add(b.aging().over90()))));
        }
        return new Report(today, List.copyOf(totals.values()), result);
    }

    private static final class Builder {
        private final OverdueBalance first;
        private final List<Title> items = new ArrayList<>();
        private final Map<UUID, Work> works = new LinkedHashMap<>();
        private int titles;
        private BigDecimal outstanding = BigDecimal.ZERO;
        private Aging aging = Aging.empty();
        private LocalDate oldest;
        private long maxDays;

        Builder(OverdueBalance first) { this.first = first; }

        void add(OverdueBalance balance, long days) {
            titles++;
            outstanding = outstanding.add(balance.outstandingAmount());
            aging = aging.plus(days, balance.outstandingAmount());
            if (oldest == null || balance.dueOn().isBefore(oldest)) oldest = balance.dueOn();
            maxDays = Math.max(maxDays, days);
            works.merge(balance.workId(), new Work(balance.workId(), balance.workName(), 1, balance.outstandingAmount()),
                    (a, b) -> new Work(a.workId(), a.workName(), a.titles() + 1, a.outstandingAmount().add(b.outstandingAmount())));
            if (items.size() < MAX_TITLES_PER_DEBTOR) items.add(new Title(balance.receivableId(), balance.reference(), balance.contractId(),
                    balance.contractName(), balance.workId(), balance.workName(), balance.dueOn(), days, balance.outstandingAmount()));
        }

        Debtor build() {
            return new Debtor(first.payerCustomerId(), first.payerName(), first.currency(), titles, outstanding, oldest, maxDays, aging,
                    works.values().stream().sorted(Comparator.comparing(Work::outstandingAmount).reversed()).toList(),
                    List.copyOf(items), titles > items.size());
        }
    }
}

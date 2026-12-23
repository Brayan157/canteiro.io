package com.renovar.canteiro.io.ppe.application;

import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.measurements.application.MeasurementCompanyBrandingLoader;
import com.renovar.canteiro.io.ppe.application.PpeHandoverService.HandoverView;
import com.renovar.canteiro.io.ppe.application.PpeSheetPdfGenerator.Document;
import com.renovar.canteiro.io.ppe.application.PpeSheetPdfGenerator.Sheet;
import com.renovar.canteiro.io.ppe.domain.PpeCatalogRepository;
import com.renovar.canteiro.io.ppe.domain.PpeHandoverRepository;
import com.renovar.canteiro.io.ppe.domain.PpePeopleRepository;
import com.renovar.canteiro.io.ppe.domain.PpePeopleRepository.Person;
import com.renovar.canteiro.io.ppe.domain.PpePersonType;
import com.renovar.canteiro.io.ppe.domain.PpeScope;
import com.renovar.canteiro.io.ppe.domain.PpeSheetContent;
import com.renovar.canteiro.io.shared.domain.BusinessCalendar;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Gera a ficha de uma pessoa, a da obra inteira e o recibo de uma entrega para assinar no papel. */
@Service
@RequiredArgsConstructor
public class PpeSheetService {
    private static final int MAX_PEOPLE = 300;

    private final PpeAccess access;
    private final PpePeopleService peopleService;
    private final PpePeopleRepository people;
    private final PpeCatalogRepository catalog;
    private final PpeHandoverService handoverService;
    private final PpeHandoverRepository handovers;
    private final PpeSignatureService signatures;
    private final MeasurementCompanyBrandingLoader branding;
    private final PpeSheetPdfGenerator pdf;
    private final AuditEventRecorder audit;
    private final BusinessCalendar calendar;

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public PpeFile person(PpePersonType type, UUID id, PpeSheetContent content, LocalDate from, LocalDate through) {
        var scope = access.require(AccessAction.EXPORT);
        requirePeriod(content, from, through);
        var sheet = sheet(scope, peopleService.require(scope, type, id), content, from, through);
        if (sheet.handovers().isEmpty()) throw empty(content);
        var file = render(scope, false, content, from, through, List.of(sheet),
                (content == PpeSheetContent.CURRENT ? "ficha-epi-" : "ficha-epi-completa-") + slug(sheet.person().name()));
        record(id, 1, content, from, through);
        return file;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public PpeFile work(UUID workId, PpeSheetContent content, LocalDate from, LocalDate through) {
        var scope = access.require(AccessAction.EXPORT);
        requirePeriod(content, from, through);
        if (!catalog.workReachable(scope, workId)) throw new TenantResourceNotFoundException("Work");
        var found = people.peopleOfWork(scope.companyId(), workId, from, through, calendar.today(scope.companyId()), MAX_PEOPLE + 1);
        if (found.size() > MAX_PEOPLE) {
            throw PpeAccess.conflict("PPE_SHEET_TOO_LARGE", "Esta obra tem mais de " + MAX_PEOPLE + " pessoas. Escolha um período menor ou gere a ficha por pessoa.");
        }
        var sheets = found.stream().map(person -> sheet(scope, person, content, from, through)).filter(sheet -> !sheet.handovers().isEmpty()).toList();
        if (sheets.isEmpty()) throw empty(content);
        var file = render(scope, false, content, from, through, sheets, content == PpeSheetContent.CURRENT ? "fichas-epi-da-obra" : "fichas-epi-completas-da-obra");
        record(workId, sheets.size(), content, from, through);
        return file;
    }

    /** Folha de uma entrega só, para imprimir e assinar. Quem entrega pode gerar. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PpeFile receipt(UUID handoverId) {
        var scope = access.require(AccessAction.DELIVER_PPE);
        var view = handoverService.view(scope, handoverService.require(scope, handoverId));
        if (view.handover().cancelled()) throw PpeAccess.conflict("PPE_HANDOVER_CANCELLED", "Este registro foi cancelado.");
        return render(scope, true, PpeSheetContent.COMPLETE, null, null, List.of(new Sheet(view.person(), List.of(view))),
                "recibo-epi-" + slug(view.person().name()) + "-" + view.handover().occurredOn());
    }

    private Sheet sheet(PpeScope scope, Person person, PpeSheetContent content, LocalDate from, LocalDate through) {
        var rows = handovers.forSheet(scope.companyId(), person.type(), person.id(), from, through);
        var views = handoverService.views(scope.companyId(), rows, Map.of(person.id(), person));
        return new Sheet(person, content == PpeSheetContent.COMPLETE ? views : views.stream().map(PpeSheetService::stillHeld).filter(view -> !view.items().isEmpty()).toList());
    }

    private static HandoverView stillHeld(HandoverView view) {
        return new HandoverView(view.handover(), view.person(), view.items().stream().filter(line -> line.item().held() > 0).toList(), List.of());
    }

    private PpeFile render(PpeScope scope, boolean receipt, PpeSheetContent content, LocalDate from, LocalDate through, List<Sheet> sheets, String name) {
        UUID company = scope.companyId();
        var brand = branding.load(company);
        try {
            byte[] bytes = pdf.render(new Document(brand.displayName(), brand.logoContent(), receipt, content, from, through, calendar.today(company),
                            calendar.zone(company), sheets),
                    handover -> signatures.drawing(company, handover));
            return new PpeFile(bytes, "application/pdf", name + ".pdf");
        } catch (IOException failure) {
            throw new UncheckedIOException("Falha ao montar a ficha de EPI", failure);
        }
    }

    private void record(UUID subject, int total, PpeSheetContent content, LocalDate from, LocalDate through) {
        var details = new HashMap<String, Object>(Map.of("people", total, "content", content.name()));
        if (from != null) details.putAll(Map.of("from", from.toString(), "through", through.toString()));
        audit.recordDirectAction(AuditModule.PPE, AuditAction.EXPORT, "PpeSheet", subject, null, null, details);
    }

    private static void requirePeriod(PpeSheetContent content, LocalDate from, LocalDate through) {
        if (content == PpeSheetContent.CURRENT && (from != null || through != null)) throw PpeAccess.invalid("O período vale só para a ficha completa.");
        if ((from == null) != (through == null)) throw PpeAccess.invalid("Informe o começo e o fim do período, ou nenhum dos dois.");
        PpeAccess.requirePlausible(from, through);
        if (from != null && from.isAfter(through)) throw PpeAccess.invalid("O começo do período precisa ser antes do fim.");
    }

    private static RuntimeException empty(PpeSheetContent content) {
        return PpeAccess.conflict("PPE_SHEET_EMPTY", content == PpeSheetContent.CURRENT ? "Não há EPI em uso para mostrar. Para ver o que já foi devolvido, escolha a ficha completa."
                : "Não há entrega nem devolução de EPI para mostrar na ficha.");
    }

    private static String slug(String name) {
        String plain = Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        return plain.isEmpty() ? "pessoa" : plain.length() > 60 ? plain.substring(0, 60) : plain;
    }
}

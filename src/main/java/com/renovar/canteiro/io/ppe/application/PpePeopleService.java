package com.renovar.canteiro.io.ppe.application;

import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.ppe.domain.PpeCatalogRepository;
import com.renovar.canteiro.io.ppe.domain.PpeHandoverRepository;
import com.renovar.canteiro.io.ppe.domain.PpeHandoverRepository.Item;
import com.renovar.canteiro.io.ppe.domain.PpePeopleRepository;
import com.renovar.canteiro.io.ppe.domain.PpePeopleRepository.External;
import com.renovar.canteiro.io.ppe.domain.PpePeopleRepository.Filter;
import com.renovar.canteiro.io.ppe.domain.PpePeopleRepository.Person;
import com.renovar.canteiro.io.ppe.domain.PpePeopleRepository.PersonRow;
import com.renovar.canteiro.io.ppe.domain.PpePersonType;
import com.renovar.canteiro.io.ppe.domain.PpeScope;
import com.renovar.canteiro.io.shared.domain.BusinessCalendar;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Funcionários e pessoas de fora que recebem EPI, com o que está em posse de cada um. */
@Service
@RequiredArgsConstructor
public class PpePeopleService {
    private final PpeAccess access;
    private final PpePeopleRepository people;
    private final PpeCatalogRepository catalog;
    private final PpeHandoverRepository handovers;
    private final AuditEventRecorder audit;
    private final BusinessCalendar calendar;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<PersonRow> list(Filter filter, int page, int size) {
        var scope = access.read();
        return people.people(scope, calendar.today(scope.companyId()), filter, page, size);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PersonDetail detail(PpePersonType type, UUID id) {
        var scope = access.read();
        var person = require(scope, type, id);
        return new PersonDetail(person, handovers.held(scope.companyId(), type, id), calendar.today(scope.companyId()));
    }

    @Transactional
    public Person createExternal(ExternalData data) {
        var scope = access.require(AccessAction.DELIVER_PPE);
        requireReach(scope, data.workId());
        var person = external(UUID.randomUUID(), data, true, 0);
        people.insertExternal(scope.companyId(), person, clock.instant());
        audit.recordDirectAction(AuditModule.PPE, AuditAction.CREATE, "PpeExternalPerson", person.id(), null, snapshot(person), null);
        return require(scope, PpePersonType.EXTERNAL, person.id());
    }

    @Transactional
    public Person updateExternal(UUID id, long expectedVersion, ExternalData data, boolean active) {
        var scope = access.require(AccessAction.DELIVER_PPE);
        var before = require(scope, PpePersonType.EXTERNAL, id);
        requireReach(scope, data.workId());
        var after = external(id, data, active, expectedVersion);
        if (!people.updateExternal(scope.companyId(), after)) throw PpeAccess.stale();
        audit.recordDirectAction(AuditModule.PPE, before.active() == active ? AuditAction.UPDATE : active ? AuditAction.REACTIVATE : AuditAction.DEACTIVATE,
                "PpeExternalPerson", id, null, snapshot(after), null);
        return require(scope, PpePersonType.EXTERNAL, id);
    }

    /** Pessoa ao alcance do usuário hoje. Fora do alcance é o mesmo que não existir. */
    Person require(PpeScope scope, PpePersonType type, UUID id) {
        return people.person(scope, calendar.today(scope.companyId()), type, id).orElseThrow(() -> new TenantResourceNotFoundException("PPE person"));
    }

    private void requireReach(PpeScope scope, UUID workId) {
        if (workId == null && !scope.allWarehouses()) throw PpeAccess.invalid("Escolha a obra em que a pessoa trabalha.");
        access.requireWork(catalog, scope, workId);
    }

    private static External external(UUID id, ExternalData data, boolean active, long version) {
        return new External(id, data.name().strip(), PpeAccess.text(data.jobTitle()), PpeAccess.text(data.employerName()), data.workId(), active, version);
    }

    private static Map<String, Object> snapshot(External person) {
        var values = new java.util.LinkedHashMap<String, Object>();
        values.put("name", person.name());
        values.put("jobTitle", person.jobTitle());
        values.put("employerName", person.employerName());
        values.put("active", person.active());
        return values;
    }

    public record ExternalData(String name, String jobTitle, String employerName, UUID workId) { }

    public record PersonDetail(Person person, List<Item> held, LocalDate today) { }
}

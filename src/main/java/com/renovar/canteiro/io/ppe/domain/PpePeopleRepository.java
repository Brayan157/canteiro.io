package com.renovar.canteiro.io.ppe.domain;

import org.springframework.data.domain.Page;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Quem recebe EPI. Sem acesso a todos os almoxarifados, só quem está hoje em uma obra liberada para o usuário. */
public interface PpePeopleRepository {
    Page<PersonRow> people(PpeScope scope, LocalDate today, Filter filter, int page, int size);
    Optional<Person> person(PpeScope scope, LocalDate today, PpePersonType type, UUID id);
    /** Quem estava na obra no período, mesmo que já tenha saído. */
    List<Person> peopleOfWork(UUID company, UUID workId, LocalDate from, LocalDate through, LocalDate today, int limit);
    /** Trava o cadastro para a pessoa não ser desativada durante a entrega. */
    void lockPerson(UUID company, PpePersonType type, UUID id);
    void insertExternal(UUID company, External person, Instant at);
    boolean updateExternal(UUID company, External person);

    /** {@code admittedOn} só existe para funcionário e só sai na ficha. */
    record Person(PpePersonType type, UUID id, String name, String registrationNumber, String jobTitle, String employerName,
                  UUID workId, String workName, boolean active, Long version, LocalDate admittedOn) { }

    record PersonRow(Person person, int heldItems, int pendingSignatures) { }

    record External(UUID id, String name, String jobTitle, String employerName, UUID workId, boolean active, long version) { }

    record Filter(String search, UUID workId, boolean pendingSignature) { }
}

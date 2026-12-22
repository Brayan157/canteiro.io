package com.renovar.canteiro.io.customers.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.customers.domain.FinalCustomerAddress;
import com.renovar.canteiro.io.customers.domain.FinalCustomerAddressRepository;
import com.renovar.canteiro.io.customers.domain.FinalCustomerContact;
import com.renovar.canteiro.io.customers.domain.FinalCustomerContactRepository;
import com.renovar.canteiro.io.customers.domain.FinalCustomerRepository;
import com.renovar.canteiro.io.customers.domain.FinalCustomerType;
import com.renovar.canteiro.io.governance.application.undo.UndoFields;
import com.renovar.canteiro.io.governance.application.undo.UndoHandler;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Desfazer do cliente, dos contatos e dos endereços. */
final class FinalCustomerUndoHandlers {
    private FinalCustomerUndoHandlers() {
    }

    private abstract static class CustomerRecord implements UndoHandler {
        private final AccessAuthorizationService authorization;

        CustomerRecord(AccessAuthorizationService authorization) {
            this.authorization = authorization;
        }

        @Override
        public boolean permitted() {
            return authorization.hasPermission(AccessModule.CUSTOMERS, AccessAction.READ)
                    && (authorization.changeAuthorizationIfAllowed(AccessModule.CUSTOMERS, ChangeOperation.UPDATE).isPresent()
                    || authorization.changeAuthorizationIfAllowed(AccessModule.CUSTOMERS, ChangeOperation.CANCEL).isPresent());
        }

        @Override
        public Optional<ChangeAuthorizationMode> authority(Map<String, Object> current, Map<String, Object> target) {
            return authorization.changeAuthorizationIfAllowed(AccessModule.CUSTOMERS,
                    FinalCustomerRecordRestoration.operation(Boolean.TRUE.equals(current.get("active")), target));
        }
    }

    @Component
    static class Customer extends CustomerRecord {
        private final FinalCustomerRepository customers;
        private final FinalCustomerManagementService service;

        Customer(AccessAuthorizationService authorization, FinalCustomerRepository customers, FinalCustomerManagementService service) {
            super(authorization);
            this.customers = customers;
            this.service = service;
        }

        @Override
        public String entityType() {
            return "FinalCustomer";
        }

        @Override
        public Map<String, Object> currentState(UUID companyId, UUID entityId) {
            return customers.findByIdAndCompanyId(entityId, companyId).map(FinalCustomerRecordRestoration::state)
                    .orElseThrow(() -> new TenantResourceNotFoundException("Final customer"));
        }

        @Override
        public List<Field> describe(UUID companyId, Map<String, Object> current, Map<String, Object> target) {
            return new UndoFields(current, target)
                    .choice("customerType", "Tipo de cliente", Map.of("INDIVIDUAL", "Pessoa física", "LEGAL", "Pessoa jurídica"))
                    .text("name", "Nome").text("document", "CPF/CNPJ").active("active").list();
        }

        @Override
        public ChangeRequest restore(UUID entityId, Map<String, Object> current, Map<String, Object> target, String reason) {
            if (!current.get("active").equals(target.get("active"))) {
                return service.changeActive(entityId, Boolean.TRUE.equals(target.get("active")), reason).changeRequest();
            }
            return service.update(entityId, new UpdateFinalCustomerCommand(FinalCustomerType.valueOf((String) target.get("customerType")),
                    (String) target.get("name"), (String) target.get("document"), reason)).changeRequest();
        }
    }

    @Component
    static class Contact extends CustomerRecord {
        private final FinalCustomerContactRepository contacts;
        private final FinalCustomerRecordRestoration restoration;

        Contact(AccessAuthorizationService authorization, FinalCustomerContactRepository contacts, FinalCustomerRecordRestoration restoration) {
            super(authorization);
            this.contacts = contacts;
            this.restoration = restoration;
        }

        @Override
        public String entityType() {
            return "FinalCustomerContact";
        }

        @Override
        public Map<String, Object> currentState(UUID companyId, UUID entityId) {
            return contacts.findByIdAndCompanyId(entityId, companyId).map(restoration::state)
                    .orElseThrow(() -> new TenantResourceNotFoundException("Final customer contact"));
        }

        @Override
        public Set<String> keepIfChangedLater() {
            return Set.of(FinalCustomerRecordRestoration.PRIMARY);
        }

        @Override
        public List<Field> describe(UUID companyId, Map<String, Object> current, Map<String, Object> target) {
            return new UndoFields(current, target).text("name", "Nome").text("email", "E-mail").text("phone", "Telefone")
                    .active("active").text(FinalCustomerRecordRestoration.PRIMARY, "Contato principal",
                            id -> contacts.findByIdAndCompanyId(UUID.fromString(id), companyId)
                                    .map(FinalCustomerContact::getName).orElse("Contato indisponível")).list();
        }

        @Override
        public ChangeRequest restore(UUID entityId, Map<String, Object> current, Map<String, Object> target, String reason) {
            return restoration.restoreContact(entityId, target, reason);
        }
    }

    @Component
    static class Address extends CustomerRecord {
        private final FinalCustomerAddressRepository addresses;
        private final FinalCustomerRecordRestoration restoration;

        Address(AccessAuthorizationService authorization, FinalCustomerAddressRepository addresses, FinalCustomerRecordRestoration restoration) {
            super(authorization);
            this.addresses = addresses;
            this.restoration = restoration;
        }

        @Override
        public String entityType() {
            return "FinalCustomerAddress";
        }

        @Override
        public Map<String, Object> currentState(UUID companyId, UUID entityId) {
            return addresses.findByIdAndCompanyId(entityId, companyId).map(restoration::state)
                    .orElseThrow(() -> new TenantResourceNotFoundException("Final customer address"));
        }

        @Override
        public Set<String> keepIfChangedLater() {
            return Set.of(FinalCustomerRecordRestoration.PRIMARY);
        }

        @Override
        public List<Field> describe(UUID companyId, Map<String, Object> current, Map<String, Object> target) {
            return new UndoFields(current, target).text("label", "Identificação").text("postalCode", "CEP").text("street", "Rua")
                    .text("number", "Número").text("complement", "Complemento").text("district", "Bairro").text("city", "Cidade")
                    .text("state", "Estado").text("country", "País").active("active")
                    .text(FinalCustomerRecordRestoration.PRIMARY, "Endereço principal",
                            id -> addresses.findByIdAndCompanyId(UUID.fromString(id), companyId).map(Address::name)
                                    .orElse("Endereço indisponível")).list();
        }

        private static String name(FinalCustomerAddress address) {
            return address.getLabel() == null ? address.getStreet() : address.getLabel();
        }

        @Override
        public ChangeRequest restore(UUID entityId, Map<String, Object> current, Map<String, Object> target, String reason) {
            return restoration.restoreAddress(entityId, target, reason);
        }
    }
}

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
import com.renovar.canteiro.io.governance.application.comparison.ComparableRecord;
import com.renovar.canteiro.io.governance.application.undo.UndoFields;
import com.renovar.canteiro.io.governance.application.undo.UndoHandler;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Desfazer do cliente, dos contatos e dos endereços. */
final class FinalCustomerUndoHandlers {
    private FinalCustomerUndoHandlers() {
    }

    private abstract static class CustomerRecord implements UndoHandler, ComparableRecord {
        private final AccessAuthorizationService authorization;

        CustomerRecord(AccessAuthorizationService authorization) {
            this.authorization = authorization;
        }

        @Override
        public AccessModule readModule() {
            return AccessModule.CUSTOMERS;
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

        /** Contato e endereço têm pedidos curtos (desativar, tornar principal) que não repetem o cadastro. */
        static Map<String, Object> childState(ChangeRequest request, Map<String, Object> current, String primaryFlag) {
            Map<String, Object> proposal = request.getSnapshot().proposedData().values();
            Map<String, Object> target = ComparableRecord.overlay(current, proposal);
            if (current.isEmpty() || FinalCustomerRecordRestoration.isRestoration(request)) return target;
            String own = request.getEntityId().toString();
            boolean deactivated = Boolean.TRUE.equals(proposal.get("deactivate"));
            if (deactivated) target.put("active", false);
            if (Boolean.TRUE.equals(proposal.get("setPrimary")) || Boolean.TRUE.equals(proposal.get(primaryFlag))) {
                target.put(FinalCustomerRecordRestoration.PRIMARY, own);
            } else if ((deactivated || proposal.containsKey(primaryFlag)) && own.equals(current.get(FinalCustomerRecordRestoration.PRIMARY))) {
                target.put(FinalCustomerRecordRestoration.PRIMARY, null);
            }
            return target;
        }

        static String childName(String label, String own, ChangeRequest request, FinalCustomerRepository customers) {
            String name = own == null || own.isBlank() ? label : label + " " + own;
            return request.getSnapshot().proposedData().values().get("customerId") instanceof String customerId
                    ? customers.findByIdAndCompanyId(UUID.fromString(customerId), request.getCompanyId())
                            .map(customer -> name + " do cliente " + customer.getName()).orElse(name)
                    : name;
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
                    .text("name", "Nome").text("document", "CPF/CNPJ").active("active")
                    .text("contacts", "Contatos").text("addresses", "Endereços").list();
        }

        @Override
        public Map<String, Object> proposedState(ChangeRequest request, Map<String, Object> current) {
            Map<String, Object> target = super.proposedState(request, current);
            // Só o cadastro novo leva contatos e endereços junto.
            target.computeIfPresent("contacts", (key, value) -> lines(value, contact ->
                    joined(" · ", contact.get("name"), contact.get("phone"), contact.get("email"))));
            target.computeIfPresent("addresses", (key, value) -> lines(value, address -> joined(", ", address.get("street"),
                    address.get("number"), address.get("complement"), address.get("district"), address.get("city"), address.get("state"))));
            return target;
        }

        private static String lines(Object value, Function<Map<?, ?>, String> format) {
            return value instanceof List<?> items
                    ? joined("; ", items.stream().map(item -> item instanceof Map<?, ?> values ? format.apply(values) : null).toArray()) : null;
        }

        private static String joined(String separator, Object... values) {
            String text = Stream.of(values).filter(Objects::nonNull).map(Object::toString).filter(value -> !value.isBlank())
                    .collect(Collectors.joining(separator));
            return text.isEmpty() ? null : text;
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
        private final FinalCustomerRepository customers;
        private final FinalCustomerRecordRestoration restoration;

        Contact(AccessAuthorizationService authorization, FinalCustomerContactRepository contacts, FinalCustomerRepository customers,
                FinalCustomerRecordRestoration restoration) {
            super(authorization);
            this.customers = customers;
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
                    .active("active").choice("primaryContact", "Contato principal", Map.of("true", "Sim", "false", "Não"))
                    .text(FinalCustomerRecordRestoration.PRIMARY, "Contato principal",
                            id -> contacts.findByIdAndCompanyId(UUID.fromString(id), companyId)
                                    .map(FinalCustomerContact::getName).orElse("Contato indisponível")).list();
        }

        @Override
        public ChangeRequest restore(UUID entityId, Map<String, Object> current, Map<String, Object> target, String reason) {
            return restoration.restoreContact(entityId, target, reason);
        }

        @Override
        public Map<String, Object> proposedState(ChangeRequest request, Map<String, Object> current) {
            return childState(request, current, "primaryContact");
        }

        @Override
        public String displayName(ChangeRequest request) {
            String own = request.getEntityId() == null ? (String) request.getSnapshot().proposedData().values().get("name")
                    : contacts.findByIdAndCompanyId(request.getEntityId(), request.getCompanyId()).map(FinalCustomerContact::getName).orElse(null);
            return childName("Contato", own, request, customers);
        }
    }

    @Component
    static class Address extends CustomerRecord {
        private final FinalCustomerAddressRepository addresses;
        private final FinalCustomerRepository customers;
        private final FinalCustomerRecordRestoration restoration;

        Address(AccessAuthorizationService authorization, FinalCustomerAddressRepository addresses, FinalCustomerRepository customers,
                FinalCustomerRecordRestoration restoration) {
            super(authorization);
            this.customers = customers;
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
                    .choice("primaryAddress", "Endereço principal", Map.of("true", "Sim", "false", "Não"))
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

        /** CEP, UF e país são gravados em formato único; sem isso, a mesma informação apareceria como mudança. */
        @Override
        public Map<String, Object> proposedState(ChangeRequest request, Map<String, Object> current) {
            Map<String, Object> target = childState(request, current, "primaryAddress");
            target.computeIfPresent("postalCode", (key, value) -> value.toString().replaceAll("\\D", ""));
            target.computeIfPresent("state", (key, value) -> value.toString().toUpperCase(Locale.ROOT));
            target.put("country", target.get("country") == null ? "BR" : target.get("country").toString().toUpperCase(Locale.ROOT));
            return target;
        }

        /** Só o rótulo: a busca da fila usa este nome e não pode alcançar a rua. */
        @Override
        public String displayName(ChangeRequest request) {
            Map<String, Object> proposal = request.getSnapshot().proposedData().values();
            String own = request.getEntityId() == null
                    ? (String) proposal.get("label")
                    : addresses.findByIdAndCompanyId(request.getEntityId(), request.getCompanyId()).map(FinalCustomerAddress::getLabel).orElse(null);
            return childName("Endereço", own, request, customers);
        }
    }
}

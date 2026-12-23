package com.renovar.canteiro.io.governance.application;

import com.renovar.canteiro.io.access.domain.RoleRepository;
import com.renovar.canteiro.io.customers.domain.FinalCustomerRepository;
import com.renovar.canteiro.io.employees.domain.EmployeeRepository;
import com.renovar.canteiro.io.governance.application.undo.AuditUndoCapture;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditActorType;
import com.renovar.canteiro.io.governance.domain.AuditEvent;
import com.renovar.canteiro.io.governance.domain.AuditPresentation;
import com.renovar.canteiro.io.identity.domain.CompanyUserRepository;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class AuditPresentationService {
    private static final String HISTORICAL = "Registro histórico indisponível";
    private static final String UNKNOWN_ACTOR = "Usuário histórico indisponível";
    private static final java.util.Set<String> GENERIC_ACTORS = java.util.Set.of("Usuário da empresa", "Proprietário da empresa");
    private static final Pattern UUID_TEXT = Pattern.compile("(?i)\\b[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\b");
    private final UserRepository userRepository;
    private final CompanyUserRepository companyUserRepository;
    private final EmployeeRepository employeeRepository;
    private final RoleRepository roleRepository;
    private final FinalCustomerRepository finalCustomerRepository;
    private final com.renovar.canteiro.io.customers.domain.FinalCustomerContactRepository customerContactRepository;
    private final com.renovar.canteiro.io.customers.domain.FinalCustomerAddressRepository customerAddressRepository;
    private final com.renovar.canteiro.io.payables.domain.SupplierRepository supplierRepository;
    private final com.renovar.canteiro.io.payables.domain.FinancialCategoryRepository categoryRepository;
    private final com.renovar.canteiro.io.payables.domain.PayableRepository payableRepository;
    private final com.renovar.canteiro.io.platform.company.domain.CompanyRepository companyRepository;
    private final com.renovar.canteiro.io.works.domain.WorkRepository workRepository;
    private final com.renovar.canteiro.io.contracts.domain.ContractRepository contractRepository;
    private final com.renovar.canteiro.io.governance.domain.ChangeRequestRepository changeRequestRepository;

    public AuditPresentation capture(UUID companyId, UUID actorUserId, AuditActorType actorType, AuditAction action,
                                     String entityType, UUID entityId, Map<String, Object> metadata) {
        String actor = resolveActorDisplayName(companyId, actorUserId, actorType, null);
        String origin = origin(metadata, actorType);
        EntityLabel entity = entity(companyId, entityType, entityId, metadata);
        if ("ContractAuthorizedTomador".equals(entityType) && metadata != null && metadata.get("tomadorName") instanceof String tomador) {
            String name = safe(tomador, "empresa");
            String text = action == AuditAction.CANCEL ? actor + " revogou a autorização de " + name + " para receber NF do contrato."
                    : actor + " autorizou " + name + " a receber NF do contrato.";
            return new AuditPresentation(actor, name + " (recebe NF do contrato)", null, safe(text, HISTORICAL), origin, null, correlationId(metadata));
        }
        if (action == AuditAction.ACCESS_DENIED) {
            return denied(actor, metadata, origin);
        }
        if ("Receivable".equals(entityType) && metadata != null && metadata.get("payerName") instanceof String payerName) {
            String payer = safe(payerName, "cliente");
            String text = "receivable-payer-from-invoice".equals(metadata.get("operation"))
                    ? actor + " confirmou o XML da NF e " + entity.name() + " passou a ser cobrado de " + payer + "."
                    : actor + " mudou quem paga " + entity.name() + " para " + payer + ".";
            return new AuditPresentation(actor, entity.name(), entity.reference(), safe(text, HISTORICAL), origin, null, correlationId(metadata));
        }
        String text = metadata != null && metadata.get(AuditUndoCapture.UNDO_OF) != null
                ? safe(actor + " desfez uma alteração em " + entity.name() + ".", HISTORICAL)
                : summary(actor, action, entity.name());
        return new AuditPresentation(actor, entity.name(), entity.reference(), text, origin,
                "support".equals(origin) ? "Atuação de suporte autorizada" : null, correlationId(metadata));
    }

    public AuditPresentation resolveLegacy(AuditEvent event) {
        AuditPresentation stored = event.getPresentation();
        if (stored == null || stored.summary() == null) {
            return capture(event.getCompanyId(), event.getActorUserId(), event.getActorType(), event.getAction(),
                    event.getEntityType(), event.getEntityId(), event.getMetadata().values());
        }
        String actor = resolveActorDisplayName(event.getCompanyId(), event.getActorUserId(), event.getActorType(),
                stored.actorDisplayName());
        if (event.getAction() == AuditAction.ACCESS_DENIED) {
            // Registros antigos guardaram o endereço técnico: a frase é refeita na leitura e o registro não muda.
            return denied(actor, event.getMetadata().values(), stored.origin());
        }
        String name = stored.entityDisplayName();
        String recorded = recordedName(event);
        if (recorded != null) {
            name = recorded;
        } else if (name == null || HISTORICAL.equals(name)) {
            name = recoverEntityName(event, name);
        }
        if (java.util.Objects.equals(actor, stored.actorDisplayName()) && java.util.Objects.equals(name, stored.entityDisplayName())) {
            return stored;
        }
        if (java.util.Objects.equals(name, stored.entityDisplayName()) && stored.actorDisplayName() != null
                && stored.summary().contains(stored.actorDisplayName())) {
            // Só o nome de quem fez mudou: preserva o texto original (ex.: eventos de acesso, tomador da NF).
            return new AuditPresentation(actor, name, stored.entityDisplayReference(),
                    safe(stored.summary().replace(stored.actorDisplayName(), actor), HISTORICAL), stored.origin(),
                    stored.supportContext(), stored.correlationId());
        }
        return new AuditPresentation(actor, name, stored.entityDisplayReference(),
                summary(actor, event.getAction(), name == null ? HISTORICAL : name), stored.origin(),
                stored.supportContext(), stored.correlationId());
    }

    private AuditPresentation denied(String actor, Map<String, Object> metadata, String origin) {
        DeniedActionDescription denied = DeniedActionDescription.of(String.valueOf(metadata.get("method")), String.valueOf(metadata.get("path")));
        return new AuditPresentation(actor, denied.area(), null,
                safe(actor + " tentou " + denied.action() + ", mas não tem permissão.", HISTORICAL), origin,
                "support".equals(origin) ? "Atuação de suporte autorizada" : null, correlationId(metadata));
    }

    private String recoverEntityName(AuditEvent event, String fallback) {
        String type = event.getEntityType();
        return switch (type) {
            case "FinalCustomer", "Role", "RolePermissions", "User", "UserRoles", "Company", "Work", "Contract", "ChangeRequest" -> {
                String current = entity(event.getCompanyId(), type, event.getEntityId(), event.getMetadata().values()).name();
                if (HISTORICAL.equals(current)) {
                    yield fallback;
                }
                if (("FinalCustomer".equals(type) || "Role".equals(type) || "Work".equals(type) || "Contract".equals(type)) && event.getAfterData() != null
                        && event.getAfterData().values().get("name") instanceof String recorded) {
                    yield safeDisplayName(recorded, current);
                }
                yield current;
            }
            default -> {
                String label = type == null ? HISTORICAL : safeType(type);
                yield HISTORICAL.equals(label) ? fallback : label;
            }
        };
    }

    /** Almoxarifado e EPI guardam o próprio nome no registro da alteração. */
    private String recordedName(AuditEvent event) {
        String label = "Warehouse".equals(event.getEntityType()) ? "Almoxarifado" : "PpeItem".equals(event.getEntityType()) ? "EPI" : null;
        if (label == null) return null;
        String name = payloadName(event.getAfterData());
        if (name == null) name = payloadName(event.getBeforeData());
        if (name == null) return null;
        return name.toLowerCase(java.util.Locale.ROOT).startsWith(label.toLowerCase(java.util.Locale.ROOT)) ? name : label + " " + name;
    }

    private String payloadName(com.renovar.canteiro.io.governance.domain.AuditPayload payload) {
        return payload != null && payload.values().get("name") instanceof String name ? safeDisplayName(name, null) : null;
    }

    /**
     * Email is a contact attribute, never the human-readable identity shown in the audit timeline.
     * It remains available as a separate field to callers already authorized to read the audit log.
     */
    public String actorEmail(AuditEvent event) {
        if (event.getActorType() == AuditActorType.SYSTEM || event.getActorUserId() == null) return null;
        return userRepository.findById(event.getActorUserId())
                .map(user -> safe(user.getEmail(), null))
                .orElse(null);
    }

    public String resolveActorDisplayName(UUID companyId, UUID userId, AuditActorType type, String storedName) {
        if (type == AuditActorType.SYSTEM) {
            return "Sistema";
        }
        String recorded = safeDisplayName(storedName, UNKNOWN_ACTOR);
        boolean generic = GENERIC_ACTORS.contains(recorded);
        if (!UNKNOWN_ACTOR.equals(recorded) && !generic) {
            return recorded;
        }
        if (generic) {
            // Nome genérico gravado antes de a pessoa ter nome: mostra o nome atual, se houver.
            if (type != AuditActorType.COMPANY_USER || companyId == null || userId == null) return recorded;
            return companyUserDisplayName(companyId, userId).orElse(recorded);
        }
        if (type != AuditActorType.COMPANY_USER || companyId == null || userId == null) {
            return UNKNOWN_ACTOR;
        }
        return companyUserDisplayName(companyId, userId).orElse(UNKNOWN_ACTOR);
    }

    private Optional<String> companyUserDisplayName(UUID companyId, UUID userId) {
        return companyUserRepository.findByUserIdAndCompanyId(userId, companyId).map(membership -> {
            String fallback = membership.isCompanyOwner() ? "Proprietário da empresa" : "Usuário da empresa";
            return employeeRepository.findFullNameByUserIdAndCompanyId(userId, companyId)
                    .map(name -> safeDisplayName(name, fallback))
                    .or(() -> userRepository.findById(userId).map(user -> safeDisplayName(user.getDisplayName(), fallback)))
                    .orElse(fallback);
        });
    }

    private String safeDisplayName(String value, String fallback) {
        if (value == null || value.contains("@") || UUID_TEXT.matcher(value).find()) {
            return fallback;
        }
        String name = safe(value, fallback);
        return name.isBlank() ? fallback : name;
    }
    private EntityLabel entity(UUID companyId, String type, UUID id, Map<String, Object> metadata) {
        if ("UserSession".equals(type)) {
            Object reason = metadata == null ? null : metadata.get("reason");
            if ("RATE_LIMITED".equals(reason)) return new EntityLabel("bloqueio por excesso de tentativas", null);
            if ("INVALID_CREDENTIALS".equals(reason)) return new EntityLabel("senha incorreta", null);
            return new EntityLabel("Acesso ao sistema", null);
        }
        if (companyId != null && id != null) {
            if ("Role".equals(type) || "RolePermissions".equals(type)) {
                String name = roleRepository.findByIdAndCompanyId(id, companyId)
                        .map(role -> safeDisplayName(role.getName(), "Papel da empresa")).orElse(HISTORICAL);
                return new EntityLabel(name, null);
            }
            if ("User".equals(type) || "UserRoles".equals(type)) {
                return new EntityLabel(companyUserDisplayName(companyId, id).orElse(HISTORICAL), null);
            }
        }
        if ("FinalCustomer".equals(type) && companyId != null && id != null) {
            return finalCustomerRepository.findByIdAndCompanyId(id, companyId)
                    .map(customer -> new EntityLabel(safeDisplayName(customer.getName(), HISTORICAL), null))
                    .orElse(new EntityLabel(HISTORICAL, null));
        }
        if (("FinalCustomerContact".equals(type) || "FinalCustomerAddress".equals(type)) && companyId != null
                && metadata != null && uuid(metadata.get("customerId")) != null) {
            String own = safeDisplayName(id == null ? null : "FinalCustomerContact".equals(type)
                    ? customerContactRepository.findByIdAndCompanyId(id, companyId).map(contact -> contact.getName()).orElse(null)
                    : customerAddressRepository.findByIdAndCompanyId(id, companyId).map(address -> address.getLabel()).orElse(null), null);
            String label = ("FinalCustomerContact".equals(type) ? "Contato" : "Endereço") + (own == null ? "" : " " + own) + " do cliente";
            return finalCustomerRepository.findByIdAndCompanyId(uuid(metadata.get("customerId")), companyId)
                    .map(customer -> new EntityLabel(label + " " + safeDisplayName(customer.getName(), ""), null))
                    .orElse(new EntityLabel(label, null));
        }
        // The tenant id scopes every lookup, so an event can only reveal names from its own company.
        if ("Company".equals(type) && companyId != null && companyId.equals(id)) {
            return companyRepository.findById(id)
                    .map(company -> new EntityLabel(safeDisplayName(company.getTradeName() != null && !company.getTradeName().isBlank()
                            ? company.getTradeName() : company.getCorporateName(), "Empresa"), null))
                    .orElse(new EntityLabel(HISTORICAL, null));
        }
        if ("Work".equals(type) && companyId != null && id != null) {
            return workRepository.findByIdAndCompanyId(id, companyId)
                    .map(work -> new EntityLabel(safeDisplayName(work.getName(), "Obra"), safe(work.getReference(), null)))
                    .orElse(new EntityLabel(HISTORICAL, null));
        }
        if ("Contract".equals(type) && companyId != null && id != null) {
            return contractRepository.findByIdAndCompanyId(id, companyId)
                    .map(contract -> new EntityLabel(safeDisplayName(contract.getName(), "Contrato"), safe(contract.getReference(), null)))
                    .orElse(new EntityLabel(HISTORICAL, null));
        }
        // Every lookup is scoped to the event's company, so an entry can only reveal names from its own tenant.
        if ("Company".equals(type) && companyId != null && companyId.equals(id)) {
            return companyRepository.findById(id)
                    .map(company -> new EntityLabel(safeDisplayName(
                            company.getTradeName() != null && !company.getTradeName().isBlank()
                                    ? company.getTradeName() : company.getCorporateName(), "Empresa"), null))
                    .orElse(new EntityLabel(HISTORICAL, null));
        }
        if ("Work".equals(type) && companyId != null && id != null) {
            return workRepository.findByIdAndCompanyId(id, companyId)
                    .map(work -> new EntityLabel(safeDisplayName(work.getName(), "Obra"), safe(work.getReference(), null)))
                    .orElse(new EntityLabel(HISTORICAL, null));
        }
        if ("Contract".equals(type) && companyId != null && id != null) {
            return contractRepository.findByIdAndCompanyId(id, companyId)
                    .map(contract -> new EntityLabel(safeDisplayName(contract.getName(), "Contrato"), safe(contract.getReference(), null)))
                    .orElse(new EntityLabel(HISTORICAL, null));
        }
        if ("ChangeRequest".equals(type) && companyId != null && id != null) {
            return changeRequestRepository.findByIdAndCompanyId(id, companyId)
                    .map(request -> new EntityLabel(changeRequestLabel(request), null))
                    .orElse(new EntityLabel(HISTORICAL, null));
        }
        if("InvoiceXmlPreview".equals(type))return new EntityLabel("Prévia de XML de nota fiscal",null);
        if ("InvoiceXmlFiscalSnapshot".equals(type)) return new EntityLabel("Evidência fiscal de nota fiscal", null);
        if ("PayablePaymentInstruction".equals(type) && id != null) return payableRepository.findByIdAndCompanyId(id,companyId)
                .map(p -> new EntityLabel("Instruções para pagamento",safe(p.getReference(),null))).orElse(new EntityLabel(HISTORICAL,null));
        if ("Payable".equals(type) && id != null) return payableRepository.findByIdAndCompanyId(id,companyId)
                .map(p -> new EntityLabel("Conta a pagar",safe(p.getReference(),null))).orElse(new EntityLabel(HISTORICAL,null));
        if ("Supplier".equals(type) && id != null) return supplierRepository.find(companyId,id)
                .map(s -> new EntityLabel(safe(s.name(),HISTORICAL),null)).orElse(new EntityLabel(HISTORICAL,null));
        if ("FinancialCategory".equals(type) && id != null) return categoryRepository.find(companyId,id)
                .map(c -> new EntityLabel(safe(c.name(),HISTORICAL),safe(c.code(),null))).orElse(new EntityLabel(HISTORICAL,null));
        UUID employeeId = "Employee".equals(type) ? id : uuid(metadata.get("employeeId"));
        if (employeeId != null) {
            return employeeRepository.findByIdAndCompanyId(employeeId, companyId)
                    .map(employee -> new EntityLabel("EmployeeAddress".equals(type) ? "Endereço principal do funcionário"
                                    : "EmployeePaymentAccount".equals(type) ? "Referência de pagamento do funcionário" : safe(employee.getFullName(), HISTORICAL),
                            employee.getRegistrationNumber() == null ? null : "Matrícula " + safe(employee.getRegistrationNumber(), "")))
                    .orElse(new EntityLabel(HISTORICAL, null));
        }
        return new EntityLabel(safeType(type), null);
    }
    /** Ex.: "Solicitação para criar conta a pagar", "Solicitação para registrar pagamento". */
    private String changeRequestLabel(com.renovar.canteiro.io.governance.domain.ChangeRequest request) {
        String type = request.getEntityType() == null ? "" : request.getEntityType();
        boolean settlement = type.endsWith("Settlement");
        String subject = settlement ? (type.startsWith("Receivable") ? "recebimento" : "pagamento")
                : type.contains("Discount") ? "desconto"
                : switch (request.getModule().name()) {
                    case "PAYABLES" -> "conta a pagar"; case "CUSTOMERS" -> "cliente"; case "WORKS" -> "obra";
                    case "CONTRACTS" -> "contrato"; case "SERVICES" -> "serviço"; case "DISCOUNTS" -> "desconto";
                    case "MEASUREMENTS" -> "medição"; case "BILLING" -> "cobrança"; case "INVOICES" -> "nota fiscal";
                    case "RECEIVABLES" -> "conta a receber"; case "USERS" -> "usuário"; case "EMPLOYEES" -> "funcionário";
                    case "WORK_DIARY" -> "diário de obra"; case "COSTS_EXPENSES" -> "custo"; default -> "registro";
                };
        String verb = switch (request.getOperation()) {
            case CREATE -> settlement ? "registrar" : "criar"; case UPDATE -> "alterar"; case CANCEL -> "cancelar";
        };
        return "Solicitação para " + verb + " " + subject;
    }

    private String summary(String actor, AuditAction action, String entity) {
        switch (action) {
            case LOGIN: return safe(actor + " entrou no sistema.", HISTORICAL);
            case LOGOUT: return safe(actor + " saiu do sistema.", HISTORICAL);
            case LOGIN_FAILED: return safe("Tentativa de entrada recusada na conta de " + actor + " (" + entity + ").", HISTORICAL);
            case ACTIVATE: return safe(actor + " ativou a própria conta.", HISTORICAL);
            case REACTIVATE: return safe(actor + " reativou " + entity + ".", HISTORICAL);
            default: break;
        }
        if(action==AuditAction.VIEW_SENSITIVE&&"Prévia de XML de nota fiscal".equals(entity))return safe(actor+" consultou a prévia de um XML de nota fiscal.",HISTORICAL);
        return safe(actor + " " + switch (action) { case CREATE -> "criou"; case UPDATE -> "atualizou"; case DEACTIVATE -> "desativou"; case CANCEL -> "cancelou"; case APPROVE -> "aprovou"; case REJECT -> "rejeitou"; case VIEW_SENSITIVE -> "visualizou dados de pagamento de"; default -> "registrou uma ação em"; } + " " + entity + ".", HISTORICAL);
    }
    private String origin(Map<String,Object> metadata, AuditActorType type) { if (type == AuditActorType.SYSTEM) return "system"; Object value=metadata.get("origin"); return value instanceof String s && s.contains("approv") ? "approval" : type == AuditActorType.PLATFORM_USER ? "support" : "direct"; }
    private String correlationId(Map<String,Object> metadata) { Object value=metadata.get("correlationId"); return value instanceof String s ? safe(s, null) : null; }
    private UUID uuid(Object value) { try { return value instanceof String s ? UUID.fromString(s) : null; } catch (IllegalArgumentException ignored) { return null; } }
    private String safeType(String type) { return switch (type) { case "EmployeeAddress" -> "Endereço principal do funcionário"; case "EmployeePaymentAccount" -> "Referência de pagamento do funcionário"; case "Invoice" -> "Nota fiscal"; case "Receivable" -> "Conta a receber"; case "Measurement" -> "Medição"; case "Warehouse" -> "Almoxarifado"; case "PpeItem" -> "Cadastro de EPI"; case "PpePurchase" -> "Compra de EPI"; case "PpeStockCount" -> "Contagem de estoque de EPI"; case "PpeHandover" -> "Entrega ou devolução de EPI"; case "PpeReturn" -> "Devolução de EPI"; case "PpeSignature" -> "Assinatura de entrega de EPI"; case "PpeExternalPerson" -> "Diarista ou terceirizado"; case "PpeSheet" -> "Ficha de EPI"; case "ContractAuthorizedTomador" -> "Empresa autorizada a receber NF do contrato";
            case "WorkDiary" -> "Diário de Obra"; case "WorkDiaryPlan" -> "Planejamento do Diário"; case "WorkDiaryReport" -> "PDF do Diário"; case "WorkDiaryZone" -> "Fuso horário do Diário"; case "DiaryPhoto" -> "Foto do Diário";
            case "WorkAccessGrant" -> "Permissão na equipe da obra"; case "WorkAssignment" -> "Lotação na obra"; case "EmployeeEmployment" -> "Vínculo de trabalho"; case "EmploymentPeriod" -> "Férias ou aviso prévio"; case "EmploymentPeriodDocument" -> "Documento de férias ou aviso prévio";
            case "EmployeeComplianceRecord" -> "Curso ou exame"; case "TrainingCertificate" -> "Certificado de curso"; case "OccupationalExamAttachment" -> "Anexo de exame";
            case "ContractService" -> "Serviço do contrato"; case "ContractDiscount" -> "Desconto do contrato"; case "ContractServiceDiscount" -> "Desconto do serviço"; case "ContractDocument" -> "Documento do contrato";
            case "MeasurementWorkflow" -> "Andamento da medição"; case "MeasurementItem", "MeasurementItemInsertion", "MeasurementItemService" -> "Item da medição"; case "MeasurementItemReorder" -> "Ordem dos itens da medição"; case "MeasurementVersion" -> "Versão da medição"; case "MeasurementRevision", "MeasurementItemCorrectiveRevision" -> "Revisão da medição"; case "MeasurementDiscount" -> "Desconto da medição"; case "MeasurementDocument" -> "Documento da medição"; case "MeasurementAccumulatedReport" -> "Relatório da medição"; case "MeasurementContinuousService" -> "Serviço da medição"; case "MeasurementServiceDestination" -> "Destino do serviço no contrato"; case "MeasurementContractComposition", "MeasurementCompositionReversal" -> "Medição somada ao contrato";
            case "BillingInstallment" -> "Cobrança"; case "BillingAllocation" -> "Serviço da cobrança"; case "InvoiceItem" -> "Item da nota fiscal"; case "InvoiceAttachment" -> "Anexo da nota fiscal"; case "TaxObligation" -> "Imposto da nota fiscal";
            case "ReceivableSettlement" -> "Recebimento"; case "ReceivableSettlementAttachment" -> "Comprovante de recebimento"; case "ReceivableCredit" -> "Crédito do cliente"; case "ReceivableRenegotiation" -> "Renegociação"; case "PayableSettlement" -> "Pagamento"; case "PayableSupplierInvoice" -> "Nota do fornecedor"; case "CompanyBankAccount" -> "Conta bancária da empresa";
            case "PlatformCharge" -> "Mensalidade"; case "PlatformChargeNotice" -> "Aviso de mensalidade"; case "Subscription", "CompanySubscriptionAccess", "SubscriptionServiceRequest" -> "Assinatura"; case "SubscriptionPriceAdjustment" -> "Reajuste da assinatura"; case "CourtesyLicense" -> "Limite de acessos da cortesia"; case "PaymentGatewayEvent" -> "Aviso do meio de pagamento"; default -> HISTORICAL; }; }
    private String safe(String value, String fallback) { if (value == null || value.isBlank()) return fallback; String clean=value.replaceAll("[\\p{Cntrl}]", " ").trim(); return clean.length() > 160 ? clean.substring(0,160) : clean; }
    private record EntityLabel(String name, String reference) { }
}

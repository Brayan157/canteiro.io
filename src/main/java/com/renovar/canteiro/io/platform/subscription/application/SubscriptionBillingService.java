package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.identity.domain.PlatformUserRole;
import com.renovar.canteiro.io.platform.subscription.domain.CompanySubscriptionAccessRepository;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformCharge;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeRepository;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeStatus;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionAccessLevel;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.CompanyCharge;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.DelinquentCharge;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.ManualPayment;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.SubscriptionOverview;
import com.renovar.canteiro.io.platform.support.application.PlatformOperatorContextHolder;
import com.renovar.canteiro.io.platform.support.domain.PlatformOperatorContext;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.shared.api.error.FieldViolation;
import com.renovar.canteiro.io.shared.infrastructure.pdf.ReceiptPdf;
import com.renovar.canteiro.io.shared.infrastructure.storage.StorageProvider;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Faturas do assinante, pagamento registrado à mão, recibo e inadimplência dos assinantes. */
@Service
public class SubscriptionBillingService {
    static final int MAX_PROOF_BYTES = 10 * 1024 * 1024;
    static final int CHARGE_HISTORY_LIMIT = 36;
    private static final ZoneId BILLING_ZONE = ZoneId.of("America/Sao_Paulo");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final Set<String> MANUAL_METHODS = Set.of("PIX", "BANK_TRANSFER", "BANK_SLIP", "CASH", "CHECK", "OTHER");
    private static final Map<String, String> METHOD_LABELS = Map.of("PIX", "Pix", "CUSTOMER_CHOICE", "Pagamento online",
            "BANK_TRANSFER", "Transferência bancária",
            "BANK_SLIP", "Boleto", "CASH", "Dinheiro", "CHECK", "Cheque", "OTHER", "Outro", "CREDIT_CARD", "Cartão de crédito");
    private static final Map<String, String> PROOF_TYPES = Map.of("pdf", "application/pdf", "jpg", "image/jpeg", "jpeg", "image/jpeg", "png", "image/png");

    private final TenantContextHolder tenants;
    private final AccessAuthorizationService authorization;
    private final PlatformOperatorContextHolder operators;
    private final SubscriptionBillingRepository billing;
    private final PlatformChargeRepository charges;
    private final CompanySubscriptionAccessRepository accessRepository;
    private final SubscriptionDunningCompanyService dunning;
    private final CompanySubscriptionAccessService accessLevels;
    private final ObjectProvider<PaymentGateway> gateways;
    private final StorageProvider storage;
    private final AuditEventRecorder audits;
    private final Clock clock;
    private final String issuerName;
    private final String issuerDocument;

    public SubscriptionBillingService(TenantContextHolder tenants, AccessAuthorizationService authorization,
                                      PlatformOperatorContextHolder operators, SubscriptionBillingRepository billing,
                                      PlatformChargeRepository charges, CompanySubscriptionAccessRepository accessRepository,
                                      SubscriptionDunningCompanyService dunning, CompanySubscriptionAccessService accessLevels, ObjectProvider<PaymentGateway> gateways,
                                      StorageProvider storage, AuditEventRecorder audits, Clock clock,
                                      @Value("${platform.billing.issuer-name:canteiro.io}") String issuerName,
                                      @Value("${platform.billing.issuer-document:}") String issuerDocument) {
        this.tenants = tenants;
        this.authorization = authorization;
        this.operators = operators;
        this.billing = billing;
        this.charges = charges;
        this.accessRepository = accessRepository;
        this.dunning = dunning;
        this.accessLevels = accessLevels;
        this.gateways = gateways;
        this.storage = storage;
        this.audits = audits;
        this.clock = clock;
        this.issuerName = issuerName == null || issuerName.isBlank() ? "canteiro.io" : issuerName.trim();
        this.issuerDocument = issuerDocument == null || issuerDocument.isBlank() ? null : issuerDocument.trim();
    }

    // ----- Visões -----

    public record ChargeView(UUID id, LocalDate dueDate, BigDecimal amount, PlatformChargeStatus status, String billingMethod,
                             String paymentUrl, LocalDate paidOn, boolean paidManually, String manualPaymentMethod,
                             boolean receiptAvailable) { }

    public record Overview(SubscriptionOverview subscription, SubscriptionAccessLevel accessLevel, List<ChargeView> charges) { }

    public record File(String filename, String contentType, byte[] content) { }

    public record RecordManualPaymentCommand(UUID chargeId, LocalDate receivedOn, BigDecimal amount, String paymentMethod, String note,
                                             String proofFilename, String proofContentType, byte[] proof) { }

    public record Aging(BigDecimal upTo30, BigDecimal from31To60, BigDecimal from61To90, BigDecimal over90) { }

    public record DelinquentChargeView(UUID chargeId, LocalDate dueDate, long daysOverdue, BigDecimal amount) { }

    public record DelinquentCompany(UUID companyId, String companyName, String companyDocument, String companyEmail,
                                    SubscriptionAccessLevel accessLevel, Instant trustUnlockExpiresAt, int charges,
                                    BigDecimal outstandingAmount, LocalDate oldestDueDate, long maxDaysOverdue, Aging aging,
                                    List<DelinquentChargeView> items) { }

    public record Delinquency(LocalDate asOf, int companies, BigDecimal outstandingAmount, Aging aging, List<DelinquentCompany> items) { }

    // ----- Lado do assinante -----

    @Transactional(readOnly = true)
    public Overview companyOverview() {
        UUID company = tenants.requireCurrentTenant().companyId();
        authorization.requirePermission(AccessModule.COMPANY, AccessAction.READ);
        var subscription = billing.currentSubscription(company).orElse(null);
        SubscriptionAccessLevel access = accessLevels.resolveAccessLevel(company);
        return new Overview(subscription, access, chargeViews(billing.chargesByCompany(company, CHARGE_HISTORY_LIMIT)));
    }

    @Transactional
    public File companyReceipt(UUID chargeId) {
        UUID company = tenants.requireCurrentTenant().companyId();
        authorization.requirePermission(AccessModule.COMPANY, AccessAction.READ);
        PlatformCharge charge = charges.findById(chargeId).filter(value -> value.getCompanyId().equals(company))
                .orElseThrow(() -> notFound("Fatura não encontrada."));
        File receipt = receipt(charge);
        audits.recordDirectAction(AuditModule.COMPANY, AuditAction.EXPORT, "PlatformCharge", chargeId, null,
                Map.of("document", "subscription-receipt"), Map.of("operation", "export-subscription-receipt"));
        return receipt;
    }

    // ----- Lado da plataforma -----

    @Transactional
    public ManualPayment recordManualPayment(RecordManualPaymentCommand command) {
        PlatformOperatorContext operator = requireOwner();
        if (command == null || command.chargeId() == null) throw invalid("chargeId", "Informe a fatura.");
        PlatformCharge initial = charges.findById(command.chargeId()).orElseThrow(() -> notFound("Fatura não encontrada."));
        accessRepository.lockCompanyId(initial.getCompanyId());
        PlatformCharge charge = charges.findByIdForUpdate(command.chargeId()).orElseThrow(() -> notFound("Fatura não encontrada."));
        LocalDate today = LocalDate.now(clock.withZone(BILLING_ZONE));
        if (command.receivedOn() == null) throw invalid("receivedOn", "Informe a data do pagamento.");
        if (command.receivedOn().isAfter(today)) throw invalid("receivedOn", "A data do pagamento não pode ser futura.");
        if (command.receivedOn().isBefore(charge.getDueDate().minusDays(60)))
            throw invalid("receivedOn", "A data do pagamento está muito antes do vencimento da fatura.");
        String method = command.paymentMethod() == null ? "" : command.paymentMethod().trim().toUpperCase(Locale.ROOT);
        if (!MANUAL_METHODS.contains(method)) throw invalid("paymentMethod", "Forma de pagamento inválida.");
        BigDecimal amount = money(command.amount());
        if (amount.compareTo(charge.getAmount()) != 0)
            throw invalid("amount", "O valor precisa ser igual ao da fatura (" + charge.getAmount().toPlainString() + ").");
        String note = command.note() == null || command.note().isBlank() ? null : command.note().trim();
        if (note != null && note.length() > 500) throw invalid("note", "Use no máximo 500 caracteres.");
        if (charge.getStatus() != PlatformChargeStatus.PENDING && charge.getStatus() != PlatformChargeStatus.OVERDUE)
            throw conflict("PLATFORM_CHARGE_NOT_PAYABLE", "Só uma fatura em aberto ou vencida aceita pagamento manual.");
        if (!billing.manualPayments(List.of(charge.getId())).isEmpty())
            throw conflict("PLATFORM_CHARGE_ALREADY_PAID_MANUALLY", "Esta fatura já tem pagamento manual registrado.");

        Proof proof = command.proof() == null || command.proof().length == 0 ? null
                : proof(command.proofFilename(), command.proofContentType(), command.proof());
        boolean synced = syncWithGateway(charge, command.receivedOn(), amount);
        UUID paymentId = UUID.randomUUID();
        String storageKey = null;
        if (proof != null) {
            storageKey = "platform-charges/" + charge.getCompanyId() + "/" + charge.getId() + "/" + paymentId + "-" + proof.filename();
            String key = storageKey;
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_ROLLED_BACK) storage.delete(key);
                }
            });
            storage.store(storageKey, command.proof());
        }
        var payment = new ManualPayment(paymentId, charge.getId(), charge.getCompanyId(), command.receivedOn(), amount, method, note,
                proof == null ? null : proof.filename(), proof == null ? null : proof.contentType(),
                proof == null ? null : command.proof().length, proof == null ? null : proof.sha256(), storageKey,
                operator.userId(), synced, clock.instant());
        billing.insertManualPayment(payment);
        PlatformChargeStatus before = charge.getStatus();
        charge.applyGatewayStatus(PlatformChargeStatus.CONFIRMED, clock.instant());
        charges.save(charge);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("status", PlatformChargeStatus.CONFIRMED.name());
        after.put("receivedOn", command.receivedOn().toString());
        after.put("amount", amount.toPlainString());
        after.put("paymentMethod", method);
        after.put("gatewaySynced", synced);
        if (proof != null) after.put("proofSha256", proof.sha256());
        audits.recordPlatformAction(charge.getCompanyId(), AuditModule.PLATFORM, AuditAction.UPDATE, "PlatformCharge", charge.getId(),
                Map.of("status", before.name()), after, Map.of("origin", "platform-manual-payment", "manualPaymentId", paymentId.toString()));
        dunning.reevaluateCompany(charge.getCompanyId());
        return payment;
    }

    @Transactional(readOnly = true)
    public ManualPayment manualPayment(UUID chargeId) {
        requireOwner();
        return billing.manualPayments(List.of(chargeId)).values().stream().findFirst()
                .orElseThrow(() -> notFound("Esta fatura não tem pagamento manual."));
    }

    @Transactional(readOnly = true)
    public File manualPaymentProof(UUID chargeId) {
        ManualPayment payment = manualPayment(chargeId);
        if (!payment.hasProof()) throw notFound("Este pagamento não tem comprovante.");
        byte[] content;
        try {
            content = storage.load(payment.proofStorageKey());
        } catch (RuntimeException unavailable) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.BUSINESS_RULE_VIOLATION, "O comprovante não está disponível agora.",
                    List.of(), "PROOF_UNAVAILABLE");
        }
        if (content == null || content.length != payment.proofSize() || !sha256(content).equals(payment.proofSha256()))
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.BUSINESS_RULE_VIOLATION, "O comprovante não confere com o registrado.",
                    List.of(), "PROOF_INTEGRITY");
        return new File(payment.proofFilename(), payment.proofContentType(), content);
    }

    @Transactional(readOnly = true)
    public File platformReceipt(UUID chargeId) {
        requireOwner();
        return receipt(charges.findById(chargeId).orElseThrow(() -> notFound("Fatura não encontrada.")));
    }

    @Transactional(readOnly = true)
    public Delinquency delinquency() {
        requireOwner();
        LocalDate today = LocalDate.now(clock);
        Map<UUID, List<DelinquentCharge>> byCompany = new LinkedHashMap<>();
        for (DelinquentCharge charge : billing.unpaidChargesDueBefore(today))
            byCompany.computeIfAbsent(charge.companyId(), ignored -> new ArrayList<>()).add(charge);
        List<DelinquentCompany> companies = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal[] totalAging = zeros();
        for (var entry : byCompany.entrySet()) {
            List<DelinquentCharge> items = entry.getValue();
            DelinquentCharge first = items.getFirst();
            BigDecimal[] aging = zeros();
            BigDecimal sum = BigDecimal.ZERO;
            long maxDays = 0;
            LocalDate oldest = first.dueDate();
            Instant trust = null;
            List<DelinquentChargeView> views = new ArrayList<>();
            for (DelinquentCharge item : items) {
                long days = ChronoUnit.DAYS.between(item.dueDate(), today);
                sum = sum.add(item.amount());
                add(aging, days, item.amount());
                add(totalAging, days, item.amount());
                maxDays = Math.max(maxDays, days);
                if (item.dueDate().isBefore(oldest)) oldest = item.dueDate();
                if (item.trustUnlockExpiresAt() != null && (trust == null || item.trustUnlockExpiresAt().isAfter(trust))) trust = item.trustUnlockExpiresAt();
                views.add(new DelinquentChargeView(item.chargeId(), item.dueDate(), days, item.amount()));
            }
            total = total.add(sum);
            companies.add(new DelinquentCompany(entry.getKey(), first.companyName(), first.companyDocument(), first.companyEmail(),
                    accessLevels.resolveAccessLevel(entry.getKey()), trust, items.size(), sum, oldest, maxDays, aging(aging), views));
        }
        companies.sort(Comparator.comparingLong(DelinquentCompany::maxDaysOverdue).reversed()
                .thenComparing(DelinquentCompany::outstandingAmount, Comparator.reverseOrder()).thenComparing(DelinquentCompany::companyName));
        return new Delinquency(today, companies.size(), total, aging(totalAging), companies);
    }

    // ----- Apoio -----

    private List<ChargeView> chargeViews(List<CompanyCharge> list) {
        List<UUID> ids = list.stream().map(CompanyCharge::id).toList();
        Map<UUID, String> links = billing.paymentLinks(ids);
        Map<UUID, ManualPayment> manual = billing.manualPayments(ids);
        LocalDate today = LocalDate.now(clock);
        return list.stream().map(charge -> {
            boolean unpaid = charge.status() == PlatformChargeStatus.PENDING || charge.status() == PlatformChargeStatus.OVERDUE;
            PlatformChargeStatus status = charge.status() == PlatformChargeStatus.PENDING && today.isAfter(charge.dueDate())
                    ? PlatformChargeStatus.OVERDUE : charge.status();
            ManualPayment payment = manual.get(charge.id());
            boolean paid = charge.status() == PlatformChargeStatus.CONFIRMED;
            return new ChargeView(charge.id(), charge.dueDate(), charge.amount(), status, charge.billingMethod(),
                    unpaid ? links.get(charge.id()) : null, paid ? paidOn(payment, charge.lastGatewayEventAt(), charge.updatedAt()) : null,
                    payment != null, payment == null ? null : payment.paymentMethod(), paid);
        }).toList();
    }

    private File receipt(PlatformCharge charge) {
        if (charge.getStatus() != PlatformChargeStatus.CONFIRMED)
            throw conflict("PLATFORM_RECEIPT_ONLY_FOR_PAID", "Só uma fatura paga gera recibo.");
        var profile = billing.companyProfile(charge.getCompanyId()).orElseThrow(() -> notFound("Empresa não encontrada."));
        ManualPayment payment = billing.manualPayments(List.of(charge.getId())).get(charge.getId());
        LocalDate paidOn = paidOn(payment, charge.getLastGatewayEventAt(), charge.getUpdatedAt());
        String method = METHOD_LABELS.getOrDefault(payment == null ? charge.getBillingMethod().name() : payment.paymentMethod(), "Outro");
        var plans = billing.currentSubscription(charge.getCompanyId()).map(SubscriptionOverview::plans).orElse(List.of());
        String amount = ReceiptPdf.money(charge.getAmount(), "BRL");
        String period = DateTimeFormatter.ofPattern("MM/yyyy").format(charge.getDueDate());
        String body = "Recebemos de " + profile.corporateName() + ", " + document(profile.document()) + ", a importância de " + amount
                + " (" + ReceiptPdf.amountInWords(charge.getAmount()) + "), referente à assinatura do canteiro.io"
                + (plans.isEmpty() ? "" : " (" + String.join(", ", plans) + ")") + " com vencimento em " + DATE.format(charge.getDueDate()) + ".";
        List<ReceiptPdf.Field> fields = new ArrayList<>();
        fields.add(new ReceiptPdf.Field("Competência", period));
        fields.add(new ReceiptPdf.Field("Data do pagamento", paidOn == null ? null : DATE.format(paidOn)));
        fields.add(new ReceiptPdf.Field("Forma de pagamento", method + (payment != null ? " (registrado pela equipe canteiro.io)" : "")));
        fields.add(new ReceiptPdf.Field("Valor", amount));
        fields.add(new ReceiptPdf.Field("Código da fatura", charge.getId().toString()));
        byte[] pdf = ReceiptPdf.render(new ReceiptPdf.Document("RECIBO", issuerName, issuerDocument == null ? null : document(issuerDocument),
                body, fields, "Recibo gerado em " + DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(BILLING_ZONE).format(clock.instant())
                        + " (horário de Brasília). Este recibo não substitui nota fiscal."));
        return new File("recibo-assinatura-" + DateTimeFormatter.ofPattern("yyyy-MM").format(charge.getDueDate()) + ".pdf", "application/pdf", pdf);
    }

    private LocalDate paidOn(ManualPayment payment, Instant gatewayEventAt, Instant updatedAt) {
        if (payment != null) return payment.receivedOn();
        Instant at = gatewayEventAt != null ? gatewayEventAt : updatedAt;
        return at == null ? null : at.atZone(BILLING_ZONE).toLocalDate();
    }

    private boolean syncWithGateway(PlatformCharge charge, LocalDate receivedOn, BigDecimal amount) {
        PaymentGateway gateway = gateways.getIfAvailable();
        if (gateway == null || !gateway.providerCode().equals(charge.getProvider())) return false;
        try {
            gateway.confirmReceivedOutside(charge.getExternalChargeId(), receivedOn, amount);
            return true;
        } catch (UnsupportedOperationException unsupported) {
            return false;
        } catch (RuntimeException failure) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, ErrorCode.BUSINESS_RULE_VIOLATION,
                    "O gateway de pagamento não confirmou a baixa. Nada foi registrado; tente de novo.", List.of(), "PAYMENT_GATEWAY_UNAVAILABLE");
        }
    }

    private record Proof(String filename, String contentType, String sha256) { }

    private Proof proof(String filename, String declaredType, byte[] content) {
        if (content.length > MAX_PROOF_BYTES) throw invalid("file", "O comprovante precisa ter até 10 MB.");
        String name = filename == null ? "" : filename.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).trim();
        if (name.isEmpty() || !name.contains(".") || name.length() > 200 || name.chars().anyMatch(Character::isISOControl))
            throw invalid("file", "Nome de arquivo inválido.");
        String expected = PROOF_TYPES.get(name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT));
        String declared = declaredType == null ? "" : declaredType.toLowerCase(Locale.ROOT).split(";")[0].trim();
        boolean magic = expected != null && switch (expected) {
            case "application/pdf" -> content.length > 4 && content[0] == '%' && content[1] == 'P' && content[2] == 'D' && content[3] == 'F';
            case "image/jpeg" -> content.length > 3 && (content[0] & 0xFF) == 0xFF && (content[1] & 0xFF) == 0xD8;
            default -> content.length > 8 && (content[0] & 0xFF) == 0x89 && content[1] == 'P' && content[2] == 'N' && content[3] == 'G';
        };
        if (!magic || !expected.equals(declared))
            throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, ErrorCode.VALIDATION_FAILED, "Envie o comprovante em PDF, JPG ou PNG.",
                    List.of(), "PROOF_TYPE");
        return new Proof(name, expected, sha256(content));
    }

    /** Só o dono da plataforma roda o ciclo de mensalidades pela API. */
    public void requirePlatformOwner() {
        requireOwner();
    }

    private PlatformOperatorContext requireOwner() {
        PlatformOperatorContext operator = operators.currentOperator()
                .orElseThrow(() -> new AccessDeniedException("É preciso ser dono da plataforma."));
        if (operator.globalRole() != PlatformUserRole.PLATFORM_OWNER) throw new AccessDeniedException("É preciso ser dono da plataforma.");
        return operator;
    }

    private static BigDecimal money(BigDecimal value) {
        if (value == null || value.signum() <= 0) throw invalid("amount", "Informe um valor positivo.");
        try {
            return value.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException invalidScale) {
            throw invalid("amount", "Use no máximo duas casas decimais.");
        }
    }

    private static BigDecimal[] zeros() {
        return new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO};
    }

    private static void add(BigDecimal[] aging, long days, BigDecimal amount) {
        int bucket = days <= 30 ? 0 : days <= 60 ? 1 : days <= 90 ? 2 : 3;
        aging[bucket] = aging[bucket].add(amount);
    }

    private static Aging aging(BigDecimal[] values) {
        return new Aging(values[0], values[1], values[2], values[3]);
    }

    static String document(String digits) {
        if (digits == null) return "";
        String only = digits.replaceAll("\\D", "");
        if (only.length() == 14) return "CNPJ " + only.replaceFirst("(\\d{2})(\\d{3})(\\d{3})(\\d{4})(\\d{2})", "$1.$2.$3/$4-$5");
        if (only.length() == 11) return "CPF " + only.replaceFirst("(\\d{3})(\\d{3})(\\d{3})(\\d{2})", "$1.$2.$3-$4");
        return "documento " + digits;
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 não está disponível.", exception);
        }
    }

    private static ApiException invalid(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED, message, List.of(new FieldViolation(field, message)));
    }

    private static ApiException conflict(String reason, String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, message, List.of(), reason);
    }

    private static ApiException notFound(String message) {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND, message);
    }
}

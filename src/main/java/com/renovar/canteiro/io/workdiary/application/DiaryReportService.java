package com.renovar.canteiro.io.workdiary.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.shared.infrastructure.storage.StorageProvider;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import com.renovar.canteiro.io.tenancy.domain.TenantContext;
import com.renovar.canteiro.io.workdiary.domain.DiaryReport;
import com.renovar.canteiro.io.workdiary.domain.DiaryReportRepository;
import com.renovar.canteiro.io.workdiary.domain.WorkDiary.Responsibility;
import com.renovar.canteiro.io.workforce.domain.WorkOperation;
import com.renovar.canteiro.io.workforce.domain.WorkforceRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Emite o PDF do período e guarda o arquivo exato, para baixar de novo e para conferir pelo código. */
@Slf4j
@Service
public class DiaryReportService {
    static final int MAX_DAYS = 93;
    static final int MAX_PHOTOS = 150;
    private static final int CODE_LENGTH = 20;
    /** Sem I, L, O e U, que se confundem ao digitar. */
    private static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

    private final TenantContextHolder tenants;
    private final WorkforceRepository workforce;
    private final AccessAuthorizationService authorization;
    private final DiaryReportRepository reports;
    private final DiaryReportPdfGenerator pdf;
    private final StorageProvider storage;
    private final AuditEventRecorder audit;
    private final Clock clock;
    private final TransactionTemplate reading;
    private final TransactionTemplate writing;
    private final String verificationUrl;
    private final SecureRandom random = new SecureRandom();

    public DiaryReportService(TenantContextHolder tenants, WorkforceRepository workforce,
                              AccessAuthorizationService authorization, DiaryReportRepository reports,
                              DiaryReportPdfGenerator pdf, StorageProvider storage, AuditEventRecorder audit, Clock clock,
                              PlatformTransactionManager transactions,
                              @Value("${security.password-reset.frontend-password-reset-url}") URI frontendPage) {
        this.tenants = tenants;
        this.workforce = workforce;
        this.authorization = authorization;
        this.reports = reports;
        this.pdf = pdf;
        this.storage = storage;
        this.audit = audit;
        this.clock = clock;
        this.reading = new TransactionTemplate(transactions);
        this.reading.setReadOnly(true);
        this.reading.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.writing = new TransactionTemplate(transactions);
        this.verificationUrl = frontendPage.resolve("/verificar").toString();
    }

    public DiaryReport issue(UUID work, LocalDate from, LocalDate through, Set<Responsibility> filter) {
        if (through.isBefore(from)) {
            throw invalid("A data final não pode ser anterior à data inicial.");
        }
        if (ChronoUnit.DAYS.between(from, through) >= MAX_DAYS) {
            throw invalid("Escolha um período de até " + MAX_DAYS + " dias.");
        }
        // Leitura e gravação em transações curtas: montar o PDF não segura conexão com o banco.
        var source = reading.execute(status -> {
            UUID company = requireExport(work).companyId();
            return reports.readSource(company, work, from, through).orElseThrow(DiaryReportService::notFound);
        });
        if (through.isAfter(LocalDate.now(clock.withZone(source.zone())))) {
            throw invalid("O período não pode terminar em data futura.");
        }
        if (source.days().isEmpty()) {
            throw invalid("Não há diário registrado nesse período.");
        }
        var occurrences = source.occurrences().stream()
                .filter(item -> filter.isEmpty() || filter.contains(item.responsibility())).toList();
        var included = new HashSet<UUID>();
        occurrences.forEach(item -> included.add(item.id()));
        var photos = source.photos().stream().filter(photo -> included.contains(photo.occurrenceId())).toList();
        if (photos.size() > MAX_PHOTOS) {
            throw invalid("O período tem " + photos.size() + " fotos. O limite do PDF é " + MAX_PHOTOS + ": escolha menos dias.");
        }
        var tenant = tenants.requireCurrentTenant();
        String code = newCode();
        Instant now = clock.instant();
        byte[] bytes = render(new DiaryReportPdfGenerator.Document(source, from, through, filter, occurrences,
                source.occurrences().size() - occurrences.size(), photos, photo -> photoContent(tenant.companyId(), photo),
                code, verificationUrl, now));
        var report = new DiaryReport(UUID.randomUUID(), work, code, source.companyName(), source.workName(), from, through,
                !filter.isEmpty(), bytes.length, DiaryPhotoContent.digest(bytes), tenant.userId(), now);
        String key = storageKey(tenant.companyId(), report.id());
        storage.store(key, bytes);
        try {
            writing.executeWithoutResult(status -> {
                // O acesso pode ter sido retirado enquanto o PDF era montado.
                requireExport(work);
                reports.insert(tenant.companyId(), report);
                record(report);
            });
        } catch (RuntimeException failure) {
            storage.delete(key);
            throw failure;
        }
        return report;
    }

    public List<DiaryReport> list(UUID work, int offset, int limit) {
        return reading.execute(status -> reports.list(requireExport(work).companyId(), work, offset, limit));
    }

    public Download download(UUID work, UUID reportId) {
        var tenant = tenants.requireCurrentTenant();
        var report = writing.execute(status -> {
            requireExport(work);
            var found = reports.find(tenant.companyId(), work, reportId).orElseThrow(DiaryReportService::notFound);
            record(found);
            return found;
        });
        byte[] bytes = storage.load(storageKey(tenant.companyId(), report.id()));
        if (!DiaryPhotoContent.digest(bytes).equals(report.sha256())) {
            throw new IllegalStateException("O PDF do diário foi alterado e não passou na verificação.");
        }
        return new Download(bytes, "diario-de-obra-" + report.from() + "-a-" + report.through() + ".pdf");
    }

    /** Aceita o código como a pessoa digita: minúsculas, espaços, hífens e letras parecidas com números. */
    public Optional<DiaryReport> verify(String typed) {
        String code = typed.toUpperCase(Locale.ROOT).replaceAll("[\\s-]", "").replace('O', '0').replace('I', '1').replace('L', '1');
        if (!code.matches("[" + ALPHABET + "]{" + CODE_LENGTH + "}")) {
            return Optional.empty();
        }
        return reading.execute(status -> reports.findByCode(code));
    }

    public static String formatCode(String code) {
        return code.replaceAll("(.{5})(?=.)", "$1-");
    }

    private byte[] render(DiaryReportPdfGenerator.Document document) {
        try {
            return pdf.render(document);
        } catch (IOException exception) {
            throw new UncheckedIOException("Falha ao montar o PDF do diário", exception);
        }
    }

    /** Uma foto ilegível não impede o relatório; o PDF informa que ela não passou na conferência. */
    private byte[] photoContent(UUID company, DiaryReport.Photo photo) {
        byte[] bytes;
        try {
            bytes = storage.load("companies/" + company + "/work-diaries/" + photo.diaryId() + "/photos/" + photo.id());
        } catch (RuntimeException failure) {
            log.warn("Foto {} indisponível na emissão do PDF do diário", photo.id(), failure);
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Não foi possível ler as fotos agora. Tente gerar o PDF novamente.");
        }
        return bytes.length == photo.sizeBytes() && DiaryPhotoContent.digest(bytes).equals(photo.sha256()) ? bytes : null;
    }

    private String newCode() {
        var code = new StringBuilder(CODE_LENGTH);
        for (int index = 0; index < CODE_LENGTH; index++) {
            code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }

    private TenantContext requireExport(UUID work) {
        var tenant = tenants.requireCurrentTenant();
        if (!workforce.hasGrant(tenant.companyId(), work, tenant.userId(), WorkOperation.READ, clock.instant())) {
            throw notFound();
        }
        authorization.requirePermission(AccessModule.WORK_DIARY, AccessAction.READ);
        authorization.requirePermission(AccessModule.WORK_DIARY, AccessAction.EXPORT);
        return tenant;
    }

    private void record(DiaryReport report) {
        audit.recordDirectAction(AuditModule.WORK_DIARY, AuditAction.EXPORT, "WorkDiaryReport", report.id(), null, null,
                Map.of("workId", report.workId().toString(), "from", report.from().toString(),
                        "through", report.through().toString(), "filtered", report.filtered()));
    }

    private static String storageKey(UUID company, UUID report) {
        return "companies/" + company + "/work-diary-reports/" + report;
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BUSINESS_RULE_VIOLATION, detail);
    }

    private static TenantResourceNotFoundException notFound() {
        return new TenantResourceNotFoundException("Diary report or work reference");
    }

    public record Download(byte[] bytes, String filename) {
    }
}

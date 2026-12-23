package com.renovar.canteiro.io.ppe.application;

import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.ppe.application.PpeHandoverService.HandoverView;
import com.renovar.canteiro.io.ppe.domain.PpeHandoverRepository;
import com.renovar.canteiro.io.ppe.domain.PpeHandoverRepository.Signature;
import com.renovar.canteiro.io.ppe.domain.PpeSignatureMethod;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;

/** Assinatura do ato: desenho na tela ou papel anexado. A imagem fica só no arquivo privado, nunca em log ou auditoria. */
@Service
@RequiredArgsConstructor
public class PpeSignatureService {
    private final PpeAccess access;
    private final PpeHandoverService handoverService;
    private final PpeHandoverRepository handovers;
    private final PpeFiles files;
    private final AuditEventRecorder audit;
    private final Clock clock;

    @Transactional(rollbackFor = IOException.class)
    public HandoverView sign(UUID handoverId, PpeSignatureMethod method, InputStream stream) throws IOException {
        var scope = access.require(AccessAction.DELIVER_PPE);
        UUID company = scope.companyId();
        handoverService.require(scope, handoverId);
        var content = method == PpeSignatureMethod.DRAWN ? PpeFiles.drawing(stream) : files.paper(stream);
        handovers.lockHandover(company, handoverId);
        var handover = handoverService.require(scope, handoverId);
        if (handover.cancelled()) throw PpeAccess.conflict("PPE_HANDOVER_CANCELLED", "Este registro foi cancelado e não pode ser assinado.");
        var previous = handovers.signature(company, handoverId);
        if (previous.isPresent()) {
            var current = previous.get();
            if (current.method() == method && current.sha256().equals(content.sha256())) return handoverService.view(scope, handover);
            if (current.method() == PpeSignatureMethod.DRAWN || method == PpeSignatureMethod.DRAWN) {
                throw PpeAccess.conflict("PPE_ALREADY_SIGNED", "Este registro já foi assinado.");
            }
        }
        UUID id = UUID.randomUUID();
        boolean encrypted = files.store(PpeFiles.signatureKey(company, handoverId, id), content, true);
        handovers.insertSignature(company, handoverId, new Signature(id, previous.map(Signature::sequence).orElse(0) + 1, method, content.contentType(),
                content.bytes().length, content.sha256(), encrypted, clock.instant()), scope.userId());
        audit.recordDirectAction(AuditModule.PPE, AuditAction.CREATE, "PpeSignature", handoverId, null,
                Map.of("method", method.name(), "replaced", previous.isPresent()), null);
        return handoverService.view(scope, handoverService.require(scope, handoverId));
    }

    @Transactional(readOnly = true)
    public PpeFile load(UUID handoverId) {
        var scope = access.require(AccessAction.DELIVER_PPE);
        handoverService.require(scope, handoverId);
        var signature = handovers.signature(scope.companyId(), handoverId).orElseThrow(() -> new TenantResourceNotFoundException("PPE signature"));
        return new PpeFile(content(scope.companyId(), handoverId, signature), signature.contentType(), null);
    }

    /** Desenho para a ficha. Papel não entra: a foto pode mostrar o CPF. */
    byte[] drawing(UUID company, UUID handoverId) {
        return handovers.signature(company, handoverId).filter(signature -> signature.method() == PpeSignatureMethod.DRAWN)
                .map(signature -> content(company, handoverId, signature)).orElse(null);
    }

    private byte[] content(UUID company, UUID handoverId, Signature signature) {
        return files.load(PpeFiles.signatureKey(company, handoverId, signature.id()), signature.sizeBytes(), signature.sha256(), signature.encrypted());
    }
}

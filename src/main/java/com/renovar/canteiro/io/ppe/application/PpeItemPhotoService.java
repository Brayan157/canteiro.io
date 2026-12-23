package com.renovar.canteiro.io.ppe.application;

import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.ppe.domain.PpeCatalogRepository;
import com.renovar.canteiro.io.ppe.domain.PpeCatalogRepository.Photo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;

/** Foto do EPI no cadastro, para quem entrega reconhecer a peça. Opcional. */
@Service
@RequiredArgsConstructor
public class PpeItemPhotoService {
    private final PpeAccess access;
    private final PpeCatalogRepository catalog;
    private final PpeFiles files;
    private final AuditEventRecorder audit;
    private final Clock clock;

    @Transactional(rollbackFor = IOException.class)
    public UUID save(UUID itemId, InputStream stream) throws IOException {
        var scope = access.require(AccessAction.MANAGE_PPE_CATALOG);
        UUID company = scope.companyId();
        requireItem(company, itemId);
        var content = PpeFiles.photo(stream);
        catalog.lockItem(company, itemId, true);
        var previous = catalog.photo(company, itemId);
        if (previous.isPresent() && previous.get().sha256().equals(content.sha256())) return previous.get().fileId();
        var photo = new Photo(UUID.randomUUID(), content.contentType(), content.bytes().length, content.sha256());
        files.store(PpeFiles.photoKey(company, itemId, photo.fileId()), content, false);
        catalog.savePhoto(company, itemId, photo, scope.userId(), clock.instant());
        previous.ifPresent(old -> files.deleteAfterCommit(PpeFiles.photoKey(company, itemId, old.fileId())));
        audit.recordDirectAction(AuditModule.PPE, AuditAction.UPDATE, "PpeItem", itemId, null, Map.of("photo", true), null);
        return photo.fileId();
    }

    @Transactional
    public void delete(UUID itemId) {
        var scope = access.require(AccessAction.MANAGE_PPE_CATALOG);
        UUID company = scope.companyId();
        requireItem(company, itemId);
        catalog.lockItem(company, itemId, true);
        var previous = catalog.photo(company, itemId);
        if (previous.isEmpty()) return;
        catalog.deletePhoto(company, itemId);
        files.deleteAfterCommit(PpeFiles.photoKey(company, itemId, previous.get().fileId()));
        audit.recordDirectAction(AuditModule.PPE, AuditAction.UPDATE, "PpeItem", itemId, null, Map.of("photo", false), null);
    }

    @Transactional(readOnly = true)
    public PpeFile load(UUID itemId) {
        UUID company = access.read().companyId();
        var photo = catalog.photo(company, itemId).orElseThrow(() -> new TenantResourceNotFoundException("PPE item photo"));
        return new PpeFile(files.load(PpeFiles.photoKey(company, itemId, photo.fileId()), photo.sizeBytes(), photo.sha256(), false), photo.contentType(), null);
    }

    private void requireItem(UUID company, UUID itemId) {
        catalog.item(company, itemId).orElseThrow(() -> new TenantResourceNotFoundException("PPE item"));
    }
}

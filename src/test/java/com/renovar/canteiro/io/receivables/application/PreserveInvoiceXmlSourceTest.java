package com.renovar.canteiro.io.receivables.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.receivables.domain.Invoice;
import com.renovar.canteiro.io.receivables.domain.InvoiceAttachment;
import com.renovar.canteiro.io.receivables.domain.InvoiceAttachmentRepository;
import com.renovar.canteiro.io.receivables.domain.InvoiceAttachmentType;
import com.renovar.canteiro.io.receivables.domain.InvoiceRepository;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.infrastructure.storage.StorageProvider;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import com.renovar.canteiro.io.tenancy.domain.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PreserveInvoiceXmlSourceTest {
    private final UUID company = UUID.randomUUID();
    private final UUID user = UUID.randomUUID();
    private final UUID contract = UUID.randomUUID();
    private final UUID invoiceId = UUID.randomUUID();
    private final UUID fileId = UUID.randomUUID();
    private final String accessKey = "1".repeat(50);
    private final Instant time = Instant.parse("2026-12-07T15:00:00Z");
    private final AccessAuthorizationService authorization = mock(AccessAuthorizationService.class);
    private final TenantContextHolder tenants = mock(TenantContextHolder.class);
    private final InvoiceRepository invoices = mock(InvoiceRepository.class);
    private final ReadInvoiceAttachmentsUseCase readAttachments = mock(ReadInvoiceAttachmentsUseCase.class);
    private final InvoiceAttachmentRepository attachments = mock(InvoiceAttachmentRepository.class);
    private final StorageProvider storage = mock(StorageProvider.class);
    private final PreviewInvoiceXmlUseCase parser = mock(PreviewInvoiceXmlUseCase.class);
    private final InvoiceXmlFiscalSnapshotRepository snapshots = mock(InvoiceXmlFiscalSnapshotRepository.class);
    private final AuditEventRecorder audit = mock(AuditEventRecorder.class);
    private final PreserveInvoiceXmlFiscalSnapshotUseCase sut = new PreserveInvoiceXmlFiscalSnapshotUseCase(tenants,
            authorization, invoices, readAttachments, attachments, storage, parser, snapshots, audit,
            mock(com.renovar.canteiro.io.receivables.application.ReceivablePayerService.class), Clock.fixed(time, ZoneOffset.UTC));

    @Test
    void preservesTheOriginalBytesAndRetriesWithoutAnotherWrite() {
        byte[] document = xml();
        Invoice invoice = authorizedInvoice();
        expectInspection(document);
        when(snapshots.insert(any(), any())).thenReturn(true);
        when(attachments.save(any())).thenAnswer(call -> persisted(call.getArgument(0)));
        TransactionSynchronizationManager.initSynchronization();
        PreserveInvoiceXmlFiscalSnapshotUseCase.View created;
        try {
            created = sut.preserveUploaded(invoiceId, document);
            TransactionSynchronizationManager.getSynchronizations().forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        assertTrue(created.created());
        assertEquals(fileId, created.snapshot().attachmentId());
        assertEquals("1.00", created.snapshot().facts().reportedFields().get("ibsAmount").value());

        when(snapshots.find(company, invoiceId)).thenReturn(Optional.of(created.snapshot()));
        InvoiceAttachment replay = mock(InvoiceAttachment.class);
        when(readAttachments.requireAttachment(invoice, fileId)).thenReturn(replay);
        when(readAttachments.verifiedContent(replay)).thenReturn(document);
        assertFalse(sut.preserveUploaded(invoiceId, document.clone()).created());
        byte[] different = document.clone();
        different[different.length - 1] = ' ';
        assertThrows(ApiException.class, () -> sut.preserveUploaded(invoiceId, different));
        verify(storage).store(any(), same(document));
        org.mockito.Mockito.verifyNoMoreInteractions(storage);
    }

    @Test
    void deletesWrittenBytesIfDatabaseRejectsTheFiscalIdentity() {
        byte[] document = xml();
        authorizedInvoice();
        expectInspection(document);
        when(snapshots.insert(any(), any())).thenReturn(false);
        when(attachments.save(any())).thenAnswer(call -> persisted(call.getArgument(0)));
        TransactionSynchronizationManager.initSynchronization();
        try {
            assertThrows(ApiException.class, () -> sut.preserveUploaded(invoiceId, document));
            TransactionSynchronizationManager.getSynchronizations().forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        var key = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(storage).store(key.capture(), same(document));
        verify(storage).delete(key.getValue());
        verifyNoInteractions(audit);
    }

    private Invoice authorizedInvoice() {
        var invoice = mock(Invoice.class);
        when(invoice.getId()).thenReturn(invoiceId);
        when(invoice.getCompanyId()).thenReturn(company);
        when(invoice.getContractId()).thenReturn(contract);
        when(invoice.getNumber()).thenReturn("17");
        when(invoice.getAccessKey()).thenReturn(accessKey);
        when(invoice.getTotalAmount()).thenReturn(new BigDecimal("1000.00"));
        when(invoice.getStatus()).thenReturn(com.renovar.canteiro.io.receivables.domain.InvoiceStatus.REGISTERED);
        when(invoice.getIssuedOn()).thenReturn(LocalDate.of(2026, 11, 2));
        when(tenants.requireCurrentTenant()).thenReturn(new TenantContext(user, company));
        when(authorization.requireChangeAuthorization(AccessModule.INVOICES, ChangeOperation.CREATE))
                .thenReturn(ChangeAuthorizationMode.DIRECT);
        when(invoices.findByIdAndCompanyIdWithLock(invoiceId, company)).thenReturn(Optional.of(invoice));
        return invoice;
    }

    private InvoiceAttachment persisted(InvoiceAttachment attachment) {
        return InvoiceAttachment.rehydrate(fileId, company, invoiceId, contract, InvoiceAttachmentType.XML,
                attachment.getOriginalFilename(), attachment.getContentType(), attachment.getContentSize(),
                attachment.getSha256(), attachment.getStorageKey(), user, time);
    }

    private void expectInspection(byte[] bytes) {
        var parsed = new NfseXmlPreviewParser().parseFiscal(bytes);
        when(parser.inspectFiscal(org.mockito.ArgumentMatchers.eq(company), org.mockito.ArgumentMatchers.eq(contract), same(bytes)))
                .thenReturn(new PreviewInvoiceXmlUseCase.Inspection(parsed, PreviewInvoiceXmlUseCase.PartyMatch.MATCH,
                        PreviewInvoiceXmlUseCase.PartyMatch.MATCH, List.of()));
    }

    private byte[] xml() {
        String document = new String(NfseXmlPreviewParserTest.xml("2", "100.00", "100.00", "900.00", ""), StandardCharsets.UTF_8);
        return document.replace("<infNFSe>", "<infNFSe Id='NFS" + accessKey + "'>")
                .replace("DPS9", "900")
                .replace("</infNFSe>", "<IBSCBS><totCIBS><vTotNF>900.00</vTotNF><gIBS><vIBSTot>1.00</vIBSTot></gIBS>"
                        + "</totCIBS></IBSCBS></infNFSe>").getBytes(StandardCharsets.UTF_8);
    }
}

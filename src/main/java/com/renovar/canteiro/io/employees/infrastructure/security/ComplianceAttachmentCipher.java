package com.renovar.canteiro.io.employees.infrastructure.security;

import com.renovar.canteiro.io.employees.domain.EmployeeComplianceAttachment;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceAttachment.Scope;
import com.renovar.canteiro.io.shared.infrastructure.storage.PrivateAttachmentCipher;

public class ComplianceAttachmentCipher {
    private final PrivateAttachmentCipher cipher;

    ComplianceAttachmentCipher(String secret) {
        cipher = new PrivateAttachmentCipher(secret);
    }

    static String readKeyFile(String location) {
        return PrivateAttachmentCipher.readKeyFile(location);
    }

    boolean usesSameKey(ComplianceAttachmentCipher other) {
        return cipher.usesSameKey(other.cipher);
    }

    public byte[] encrypt(Scope scope, EmployeeComplianceAttachment attachment, byte[] bytes) {
        return cipher.encrypt(context(scope, attachment), bytes);
    }

    public byte[] decrypt(Scope scope, EmployeeComplianceAttachment attachment, byte[] envelope) {
        return cipher.decrypt(context(scope, attachment), attachment.sizeBytes(), envelope);
    }

    private String context(Scope scope, EmployeeComplianceAttachment attachment) {
        return scope.storageKey(attachment.id()) + "|" + attachment.contentType() + "|" + attachment.sizeBytes();
    }
}

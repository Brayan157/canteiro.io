package com.renovar.canteiro.io.documents.infrastructure;

import com.renovar.canteiro.io.shared.infrastructure.storage.PrivateAttachmentCipher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class ContractDocumentCryptoConfiguration {
    @Bean("contractDocumentCipher")
    @ConditionalOnProperty(name = "security.contract-documents.key-file")
    PrivateAttachmentCipher contractDocumentCipher(@Value("${security.contract-documents.key-file}") String keyFile) {
        return new PrivateAttachmentCipher(PrivateAttachmentCipher.readKeyFile(keyFile));
    }
}

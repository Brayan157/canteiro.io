package com.renovar.canteiro.io.governance.application.undo;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

/** AES-256-GCM com chave derivada, exclusiva do Desfazer, e contexto de empresa e evento autenticado. */
@Component
public class AuditUndoCipher {
    private static final int NONCE_BYTES = 12;
    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec key;
    /** Próprio, sem as opções da API: um campo vazio precisa continuar no estado. */
    private final JsonMapper mapper = JsonMapper.builder().build();

    public AuditUndoCipher(@Value("${security.employee-payment-data.encryption-key}") String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.trim().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            key = new SecretKeySpec(mac.doFinal("canteiro:audit-undo:v1".getBytes(StandardCharsets.UTF_8)), "AES");
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Não foi possível preparar a chave do Desfazer.", exception);
        }
    }

    public String encrypt(UUID companyId, UUID eventId, String slot, Map<String, Object> state) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] encrypted = transform(Cipher.ENCRYPT_MODE, companyId, eventId, slot, nonce, mapper.writeValueAsBytes(state));
        byte[] envelope = Arrays.copyOf(nonce, NONCE_BYTES + encrypted.length);
        System.arraycopy(encrypted, 0, envelope, NONCE_BYTES, encrypted.length);
        return Base64.getEncoder().encodeToString(envelope);
    }

    public Map<String, Object> decrypt(UUID companyId, UUID eventId, String slot, String value) {
        byte[] envelope = Base64.getDecoder().decode(value);
        byte[] plain = transform(Cipher.DECRYPT_MODE, companyId, eventId, slot, Arrays.copyOf(envelope, NONCE_BYTES),
                Arrays.copyOfRange(envelope, NONCE_BYTES, envelope.length));
        return mapper.readValue(plain, new TypeReference<>() { });
    }

    private byte[] transform(int mode, UUID companyId, UUID eventId, String slot, byte[] nonce, byte[] bytes) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(128, nonce));
            cipher.updateAAD((companyId + "|" + eventId + "|" + slot).getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(bytes);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Não foi possível ler o valor anterior desta alteração.");
        }
    }
}

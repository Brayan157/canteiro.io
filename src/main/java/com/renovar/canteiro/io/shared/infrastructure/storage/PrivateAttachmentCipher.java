package com.renovar.canteiro.io.shared.infrastructure.storage;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

public final class PrivateAttachmentCipher {
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BYTES = 16;
    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec key;

    public PrivateAttachmentCipher(String secret) {
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(secret);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("A chave dos anexos precisa estar em base64.");
        }
        if (decoded.length != 32) {
            throw new IllegalStateException("Os anexos privados exigem uma chave própria de 32 bytes em base64.");
        }
        key = new SecretKeySpec(decoded, "AES");
    }

    public static String readKeyFile(String location) {
        Path path = Path.of(location);
        try {
            if (path.isAbsolute() && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && Files.size(path) <= 48) {
                return Files.readString(path, StandardCharsets.US_ASCII).strip();
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Não foi possível ler o arquivo da chave dos anexos.");
        }
        throw new IllegalStateException("Configure o arquivo da chave dos anexos privados.");
    }

    public boolean usesSameKey(PrivateAttachmentCipher other) {
        return key.equals(other.key);
    }

    public byte[] encrypt(String context, byte[] bytes) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] encrypted = transform(Cipher.ENCRYPT_MODE, context, nonce, bytes);
        return ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array();
    }

    public byte[] decrypt(String context, int size, byte[] envelope) {
        if (envelope.length != size + NONCE_BYTES + TAG_BYTES) {
            throw new IllegalStateException("O anexo protegido está corrompido.");
        }
        var payload = ByteBuffer.wrap(envelope);
        byte[] nonce = new byte[NONCE_BYTES];
        byte[] encrypted = new byte[payload.remaining() - NONCE_BYTES];
        payload.get(nonce).get(encrypted);
        return transform(Cipher.DECRYPT_MODE, context, nonce, encrypted);
    }

    private byte[] transform(int mode, String context, byte[] nonce, byte[] bytes) {
        try {
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(TAG_BYTES * 8, nonce));
            cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(bytes);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Não foi possível validar o anexo protegido.");
        }
    }
}

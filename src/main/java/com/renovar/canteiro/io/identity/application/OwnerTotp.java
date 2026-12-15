package com.renovar.canteiro.io.identity.application;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

@Component
final class OwnerTotp {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final SecretKeySpec key;

    OwnerTotp(Environment env) {
        String encoded = env.getProperty("security.mfa.encryption-key", "");
        if (encoded.isBlank() && env.matchesProfiles("test & !prod")) {
            key = new SecretKeySpec(random(32), "AES");
            return;
        }
        byte[] raw = Base64.getDecoder().decode(encoded);
        if (raw.length != 32 || encoded.equals(env.getProperty("security.jwt.secret"))
                || encoded.equals(env.getProperty("security.employee-payment-data.encryption-key"))
                || encoded.equals(env.getProperty("security.payable-payment-data.encryption-key"))) {
            throw new IllegalStateException("Configure uma MFA_ENCRYPTION_KEY exclusiva de 32 bytes em Base64.");
        }
        key = new SecretKeySpec(raw, "AES");
    }

    static byte[] random(int count) {
        byte[] value = new byte[count];
        RANDOM.nextBytes(value);
        return value;
    }

    static String randomHex(int count) {
        return HexFormat.of().withUpperCase().formatHex(random(count));
    }

    static String base32(byte[] bytes) {
        StringBuilder value = new StringBuilder();
        int buffer = 0;
        int bits = 0;
        for (byte b : bytes) {
            buffer = (buffer << 8) | (b & 255);
            bits += 8;
            while (bits >= 5) {
                bits -= 5;
                value.append("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".charAt((buffer >> bits) & 31));
            }
        }
        if (bits != 0) throw new IllegalArgumentException("Expected a multiple of five bytes");
        return value.toString();
    }

    byte[] seal(UUID user, byte[] secret) {
        byte[] nonce = random(12);
        byte[] encrypted = crypt(Cipher.ENCRYPT_MODE, user, nonce, secret);
        return ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array();
    }

    byte[] open(UUID user, byte[] sealed) {
        ByteBuffer input = ByteBuffer.wrap(sealed);
        byte[] nonce = new byte[12];
        input.get(nonce);
        byte[] encrypted = new byte[input.remaining()];
        input.get(encrypted);
        return crypt(Cipher.DECRYPT_MODE, user, nonce, encrypted);
    }

    private byte[] crypt(int mode, UUID user, byte[] nonce, byte[] value) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(user.toString().getBytes(StandardCharsets.US_ASCII));
            return cipher.doFinal(value);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Falha na proteção do segundo fator.", failure);
        }
    }

    static long match(byte[] secret, long counter, long last, String code) {
        if (!code.matches("[0-9]{6}")) return -1;
        for (long step = counter - 1; step <= counter + 1; step++) {
            if (step > last && MessageDigest.isEqual(code.getBytes(StandardCharsets.US_ASCII),
                    generate(secret, step).getBytes(StandardCharsets.US_ASCII))) return step;
        }
        return -1;
    }

    static String generate(byte[] secret, long counter) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret, "HmacSHA1"));
            byte[] digest = mac.doFinal(ByteBuffer.allocate(8).putLong(counter).array());
            int offset = digest[digest.length - 1] & 15;
            int binary = ByteBuffer.wrap(digest).getInt(offset) & 0x7fffffff;
            return String.format(Locale.ROOT, "%06d", binary % 1_000_000);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException(failure);
        }
    }
}

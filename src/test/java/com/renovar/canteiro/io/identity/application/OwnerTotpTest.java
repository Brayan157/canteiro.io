package com.renovar.canteiro.io.identity.application;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OwnerTotpTest {
    @Test
    void rfc6238Sha1SixDigitsAndCounterReplay() {
        byte[] secret = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", OwnerTotp.base32(secret));
        assertEquals("287082", OwnerTotp.generate(secret, 59L / 30));
        assertEquals("081804", OwnerTotp.generate(secret, 1111111109L / 30));
        assertEquals(1, OwnerTotp.match(secret, 2, -1, "287082"));
        assertEquals(-1, OwnerTotp.match(secret, 2, 1, "287082"));
        assertEquals(-1, OwnerTotp.match(secret, 3, -1, "287082"));
    }

    @Test
    void encryptedSecretBoundToOwnerAndRequiresDedicatedKey() {
        var env = new MockEnvironment();
        env.setActiveProfiles("prod");
        assertThrows(IllegalStateException.class, () -> new OwnerTotp(env));
        var key = Base64.getEncoder().encodeToString(OwnerTotp.random(32));
        env.setProperty("security.mfa.encryption-key", key);
        var crypt = new OwnerTotp(env);
        var owner = UUID.randomUUID();
        byte[] seed = OwnerTotp.random(20);
        byte[] sealed = crypt.seal(owner, seed);
        assertArrayEquals(seed, crypt.open(owner, sealed));
        assertThrows(IllegalStateException.class, () -> crypt.open(UUID.randomUUID(), sealed));
        sealed[15] ^= 1;
        assertThrows(IllegalStateException.class, () -> crypt.open(owner, sealed));
        env.setProperty("security.jwt.secret", key);
        assertThrows(IllegalStateException.class, () -> new OwnerTotp(env));
    }
}

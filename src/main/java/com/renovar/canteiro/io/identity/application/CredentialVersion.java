package com.renovar.canteiro.io.identity.application;

import com.renovar.canteiro.io.identity.domain.User;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Arrays;

/**
 * Versão da credencial gravada no access token (claim {@code cv}).
 *
 * <p>Deriva do hash BCrypt atual: cada troca ou redefinição de senha gera um hash novo (salt novo), então
 * todo access token emitido antes deixa de ser aceito imediatamente, sem esperar o vencimento de 15 minutos.
 * Não expõe o hash: é um resumo SHA-256 truncado, sem utilidade para quebrar a senha.</p>
 */
public final class CredentialVersion {

    public static final String CLAIM = "cv";

    private CredentialVersion() {
    }

    public static String of(User user) {
        String hash = user.getPasswordHash() == null ? "" : user.getPasswordHash();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(("canteiro-credential:" + hash).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(digest, 12));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 não está disponível.", error);
        }
    }
}

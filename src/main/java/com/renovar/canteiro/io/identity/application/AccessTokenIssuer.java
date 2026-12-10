package com.renovar.canteiro.io.identity.application;

import com.renovar.canteiro.io.identity.domain.User;

import java.util.UUID;

public interface AccessTokenIssuer {

    /** Claim com a sessão de login; o access token só vale enquanto a sessão tiver refresh token vivo. */
    String SESSION_CLAIM = "sid";

    String issue(User user, UUID sessionId);
}

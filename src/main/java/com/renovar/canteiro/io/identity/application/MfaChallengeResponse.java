package com.renovar.canteiro.io.identity.application;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record MfaChallengeResponse(String challengeToken, Instant expiresAt, Step step,
                                   String secret, List<String> recoveryCodes) implements LoginResult {
    public enum Step { SETUP, VERIFY }

    @Override public String toString() { return "MfaChallengeResponse[" + step + "]"; }
}

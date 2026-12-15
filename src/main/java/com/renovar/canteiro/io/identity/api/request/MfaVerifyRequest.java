package com.renovar.canteiro.io.identity.api.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record MfaVerifyRequest(@NotBlank @Size(max = 128) String challengeToken,
                               @NotBlank @Size(max = 32) String code) {
    @Override public String toString() { return "MfaVerifyRequest[redacted]"; }
}

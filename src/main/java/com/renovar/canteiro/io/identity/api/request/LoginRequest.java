package com.renovar.canteiro.io.identity.api.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

public record LoginRequest(
        @NotBlank @Email String email,
        @NotBlank String password,
        @io.swagger.v3.oas.annotations.media.Schema(description = "Opcional; padrão false.") Boolean rememberAccess
) {
}

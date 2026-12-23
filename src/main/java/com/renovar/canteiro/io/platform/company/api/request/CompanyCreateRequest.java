package com.renovar.canteiro.io.platform.company.api.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CompanyCreateRequest(
        @NotBlank(message = "Informe a razão social.")
        @Size(max = 255, message = "A razão social aceita até 255 caracteres.")
        String corporateName,
        @Size(max = 255, message = "O nome fantasia aceita até 255 caracteres.")
        String tradeName,
        @NotBlank(message = "Informe o CNPJ ou CPF.")
        @Size(max = 20, message = "O documento aceita até 20 caracteres.")
        String document,
        @NotBlank(message = "Informe o e-mail.")
        @Email(message = "Informe um e-mail válido.")
        String email,
        @Size(max = 20, message = "O telefone aceita até 20 caracteres.")
        String phone,
        @Size(max = 255, message = "O endereço aceita até 255 caracteres.")
        String address,
        @Size(max = 255, message = "O logo aceita até 255 caracteres.")
        String logo
) {
}

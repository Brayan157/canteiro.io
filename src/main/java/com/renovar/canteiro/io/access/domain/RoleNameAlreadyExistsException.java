package com.renovar.canteiro.io.access.domain;

import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.shared.api.error.FieldViolation;
import org.springframework.http.HttpStatus;

import java.util.List;

/** Nome de papel repetido na empresa (sem diferenciar maiúsculas), inclusive igual a papel desativado. */
public class RoleNameAlreadyExistsException extends ApiException {

    private static final String MESSAGE = "Já existe um papel com esse nome nesta empresa, inclusive entre os desativados.";

    public RoleNameAlreadyExistsException() {
        super(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, MESSAGE,
                List.of(new FieldViolation("name", MESSAGE)), "ROLE_NAME_ALREADY_EXISTS");
    }
}

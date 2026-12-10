package com.renovar.canteiro.io.access.application;

public record CreateCompanyEmployeeCommand(String email, String name) {
    public CreateCompanyEmployeeCommand(String email) {
        this(email, null);
    }
}

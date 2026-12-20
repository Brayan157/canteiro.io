package com.renovar.canteiro.io;

import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Duration;
import java.util.Map;

/** PostgreSQL 17 Debian. Somente bancos descartáveis dos testes de integração. */
public final class PostgresTestDatabase {
    private PostgresTestDatabase() {}

    public static PostgreSQLContainer create() {
        return new PostgreSQLContainer("postgres:17")
                .withTmpFs(Map.of("/var/lib/postgresql/data", "rw,size=512m"))
                .withStartupTimeout(Duration.ofMinutes(3));
    }
}

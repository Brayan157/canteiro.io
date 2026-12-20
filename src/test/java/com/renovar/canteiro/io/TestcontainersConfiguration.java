package com.renovar.canteiro.io;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.postgresql.PostgreSQLContainer;

@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

	@Bean
	@ServiceConnection
	PostgreSQLContainer postgresContainer() {
		return PostgresTestDatabase.create()
				.withDatabaseName("canteiro_test")
				.withUsername("canteiro_test")
				.withPassword("canteiro_test");
	}

}

package com.anish.e_commerce.integration;

import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@TestPropertySource(
    properties = {
        "spring.datasource.url=unused",
        "spring.datasource.username=unused",
        "spring.datasource.password=unused",
    }
)
class OrderFlowIntegrationTest extends OrderFlowScenarios {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
}

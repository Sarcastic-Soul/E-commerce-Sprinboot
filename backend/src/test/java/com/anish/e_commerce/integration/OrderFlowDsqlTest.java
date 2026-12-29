package com.anish.e_commerce.integration;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.TestPropertySource;

/**
 * The same scenarios on a real Aurora DSQL cluster, which has no row locks and
 * reports clashes at commit instead. Skipped unless DSQL_TEST_URL points at a
 * throwaway cluster; see the README.
 */
@EnabledIfEnvironmentVariable(named = "DSQL_TEST_URL", matches = ".+")
@TestPropertySource(
    properties = {
        "spring.datasource.url=${DSQL_TEST_URL}",
        "spring.datasource.username=admin",
        "spring.datasource.password=${DSQL_TEST_TOKEN}",
        // From a laptop every statement takes ~40 ms, far longer than inside the region,
        // so the queue for one busy product moves that much slower too.
        "app.transaction.retry-budget=120s",
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.flyway.execute-in-transaction=false",
        "spring.flyway.placeholders.async=async",
    }
)
class OrderFlowDsqlTest extends OrderFlowScenarios {}

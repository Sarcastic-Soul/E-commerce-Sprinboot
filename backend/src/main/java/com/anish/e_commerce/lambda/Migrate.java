package com.anish.e_commerce.lambda;

import org.flywaydb.core.Flyway;

/**
 * Brings the Aurora DSQL schema up to date. A deploy step, not a Lambda: it runs
 * once, before the new code. Usage: Migrate <cluster endpoint>
 */
public final class Migrate {

    private Migrate() {}

    public static void main(String[] args) {
        Flyway.configure()
            .driver("software.amazon.dsql.jdbc.DSQLConnector")
            .dataSource("jdbc:aws-dsql:postgresql://" + args[0] + "/postgres?user=admin", "admin", null)
            .executeInTransaction(false)
            .placeholders(java.util.Map.of("async", "async"))
            .load()
            .migrate();
    }
}

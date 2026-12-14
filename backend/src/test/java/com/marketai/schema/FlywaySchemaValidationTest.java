package com.marketai.schema;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Builds an empty PostgreSQL database from the Flyway scripts alone and starts the application
 * on it with {@code ddl-auto: validate}, the production setting — so an entity change without a
 * matching migration fails here rather than at deploy. Needs a throwaway database in
 * SCHEMA_PG_URL (CI provides one); skipped otherwise. The Flyway settings mirror application.yml
 * (which the test classpath's own application.yml shadows), so a database that already has
 * tables is baselined at V1 instead of rejected.
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "SCHEMA_PG_URL", matches = ".+")
@TestPropertySource(properties = {
    "spring.datasource.url=${SCHEMA_PG_URL}",
    "spring.datasource.username=${SCHEMA_PG_USER}",
    "spring.datasource.password=${SCHEMA_PG_PASSWORD}",
    "spring.datasource.driver-class-name=org.postgresql.Driver",
    "spring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect",
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.flyway.enabled=true",
    "spring.flyway.locations=classpath:db/migration",
    "spring.flyway.baseline-on-migrate=true",
    "spring.flyway.baseline-version=1"
})
class FlywaySchemaValidationTest {

    @Autowired
    private Flyway flyway;

    @Test
    void migrationsProduceTheSchemaTheEntitiesExpect() {
        assertThat(flyway.info().pending()).isEmpty();
        assertThat(flyway.info().applied()).isNotEmpty();
        MigrationInfo[] all = flyway.info().all();
        assertThat(flyway.info().current().getVersion()).isEqualTo(all[all.length - 1].getVersion());
    }
}

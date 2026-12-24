package com.marketai.schema;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Flyway is the only thing that changes the schema. The repairs that used to run at every startup
 * live in V14, and no application code issues DDL (PriceHistoryIntegrity's opt-in index is the one
 * documented exception: it can only be built after a consented de-duplication).
 */
class StartupSchemaPatchesMigrationTest {

    private static String v14() throws IOException {
        try (InputStream in = StartupSchemaPatchesMigrationTest.class
                .getResourceAsStream("/db/migration/V14__startup_schema_patches.sql")) {
            assertThat(in).as("V14 migration on the classpath").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void v14CarriesTheFormerStartupPatches() throws IOException {
        assertThat(v14())
            .contains("UPDATE credit_cards SET version = 0 WHERE version IS NULL;")
            .contains("CREATE INDEX IF NOT EXISTS idx_fixed_dep_user_status")
            .contains("CREATE INDEX IF NOT EXISTS idx_email_otp_email")
            .contains("ADD COLUMN IF NOT EXISTS proceeds_status varchar(20) NOT NULL DEFAULT 'SETTLED'")
            .contains("CREATE UNIQUE INDEX IF NOT EXISTS uq_pending_pdf_imported_content")
            .contains("ALTER TABLE holdings ALTER COLUMN current_price TYPE numeric(18,4);")
            .contains("UPDATE processed_emails SET status = 'GONE' WHERE type = 'DELETED' AND status = 'SKIPPED';")
            .contains("END IF; END $$;");
    }

    @Test
    void v14StatementsAreAllIdempotentForms() throws IOException {
        for (String line : v14().split("\n")) {
            String s = line.strip();
            if (s.startsWith("CREATE INDEX") || s.startsWith("CREATE UNIQUE INDEX")) assertThat(s).contains("IF NOT EXISTS");
            if (s.startsWith("DROP ")) assertThat(s).contains("IF EXISTS");
            if (s.contains("ADD COLUMN")) assertThat(s).contains("IF NOT EXISTS");
        }
    }

    @Test
    void noApplicationCodeRunsSchemaDdlAtStartup() throws IOException {
        Path main = Path.of("src/main/java");
        try (Stream<Path> files = Files.walk(main)) {
            var offenders = files.filter(p -> p.toString().endsWith(".java"))
                .filter(p -> !p.endsWith(Path.of("market/service/PriceHistoryIntegrity.java")))
                .filter(p -> {
                    try {
                        String src = Files.readString(p).toUpperCase();
                        return src.contains("\"ALTER TABLE") || src.contains("\"CREATE TABLE")
                            || src.contains("\"CREATE INDEX") || src.contains("\"CREATE UNIQUE INDEX");
                    } catch (IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                })
                .toList();
            assertThat(offenders).isEmpty();
        }
    }
}

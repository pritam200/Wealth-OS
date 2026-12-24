package com.marketai.schema;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.util.Map;
import java.util.TreeMap;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Flyway refuses to start when two scripts share a version, and the H2 test profile never runs
 * Flyway — so without this check a clash only shows up at deploy.
 */
class MigrationVersionUniquenessTest {

    private static final Pattern NAME = Pattern.compile("V(\\d+(?:[._]\\d+)*)__.+\\.sql");

    @Test
    void everyMigrationHasItsOwnVersion() throws Exception {
        Resource[] scripts = new PathMatchingResourcePatternResolver().getResources("classpath:db/migration/*.sql");
        assertThat(scripts).isNotEmpty();
        Map<String, List<String>> byVersion = new TreeMap<>();
        for (Resource r : scripts) {
            Matcher m = NAME.matcher(r.getFilename());
            assertThat(m.matches()).as("Flyway name pattern: %s", r.getFilename()).isTrue();
            byVersion.computeIfAbsent(m.group(1).replace('_', '.'), k -> new ArrayList<>()).add(r.getFilename());
        }
        assertThat(byVersion.values()).allSatisfy(files -> assertThat(files).as("same version").hasSize(1));
    }
}

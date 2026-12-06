package io.github.carloslimajlle.liquimanager.intellij.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.junit.Test;

import io.github.carloslimajlle.liquimanager.client.EffectivePolicies;
import io.github.carloslimajlle.liquimanager.policy.PolicyEngine;
import io.github.carloslimajlle.liquimanager.policy.Severity;

/**
 * The package embedded in the plugin is the server's {@code default} package. The server builds that package in its
 * seed; this test reads the seed and fails when the two differ, so a check added to one is not forgotten in the other.
 */
public class DefaultPoliciesTest {

    private static final String DEFAULT_PACKAGE_ID = "18e3a699-a53d-559a-ad06-074c7051d818";

    /** One row of policy_check: {@code ('uuid', null, 'Code', ... 'KIND', severity, ...}. */
    private static final Pattern CHECK_ROW = Pattern.compile(
            "\\(\\s*'[0-9a-f-]{36}',\\s*null,\\s*'(\\w+)',.*?'(BUILTIN|REGEX|SQL_PATTERN|SPEL|CHAINED)',\\s*(\\d)\\s*,",
            Pattern.DOTALL);

    /** A statement that puts checks into the default package, up to the end of its code list. */
    private static final Pattern PACKAGE_INSERT = Pattern.compile(
            "insert into policy_package_check\\s*\\(package_id, check_id\\)\\s*select\\s*'" + DEFAULT_PACKAGE_ID
                    + "'.*?code in \\((.*?)\\)", Pattern.DOTALL);

    private static final Pattern QUOTED = Pattern.compile("'(\\w+)'");

    @Test
    public void theEmbeddedPackageIsTheServerDefault() throws IOException {
        Map<String, Integer> severities = new TreeMap<>();
        Set<String> inPackage = new TreeSet<>();
        try (var files = Files.list(seedDirectory())) {
            for (Path seed : files.filter(p -> p.getFileName().toString().endsWith("checks.sql")).sorted().toList()) {
                String sql = Files.readString(seed, StandardCharsets.UTF_8);
                Matcher row = CHECK_ROW.matcher(sql);
                while (row.find()) {
                    severities.put(row.group(1), Integer.parseInt(row.group(3)));
                }
                Matcher insert = PACKAGE_INSERT.matcher(sql);
                while (insert.find()) {
                    Matcher code = QUOTED.matcher(insert.group(1));
                    while (code.find()) {
                        inPackage.add(code.group(1));
                    }
                }
            }
        }
        assertTrue("the seed was not read: " + seedDirectory(), inPackage.size() > 30);

        EffectivePolicies embedded = PolicySource.embedded();
        Map<String, Integer> shipped = embedded.checks().stream()
                .collect(Collectors.toMap(EffectivePolicies.Check::code, EffectivePolicies.Check::severity, (a, b) -> a, TreeMap::new));

        assertEquals("checks of the default package", inPackage, shipped.keySet());
        for (String code : inPackage) {
            assertNotNull("no severity in the seed for " + code, severities.get(code));
            assertEquals("severity of " + code, severities.get(code), shipped.get(code));
        }
        assertEquals("default", embedded.name());
        assertEquals(Severity.BLOCK_THRESHOLD_NONPROD, embedded.blockThreshold());
    }

    @Test
    public void everyEmbeddedCheckIsImplementedByTheEngine() {
        Set<String> implemented = PolicyEngine.withBuiltins().implementedCodes();
        Set<String> missing = PolicySource.embedded().checks().stream().map(EffectivePolicies.Check::code)
                .filter(code -> !implemented.contains(code)).collect(Collectors.toCollection(TreeSet::new));
        assertTrue("checks the engine would skip in silence: " + missing, missing.isEmpty());
    }

    @Test
    public void productionTakesTheStricterThreshold() {
        assertEquals(Severity.BLOCK_THRESHOLD_PROD, PolicySource.load(null, true).policies().blockThreshold());
        assertEquals(Severity.BLOCK_THRESHOLD_NONPROD, PolicySource.load(null, false).policies().blockThreshold());
    }

    @Test
    public void aProjectFileReplacesTheDefault() throws IOException {
        Path project = Files.createTempDirectory("lqm-project");
        Files.createDirectories(project.resolve(".lqm"));
        Files.writeString(project.resolve(PolicySource.PROJECT_FILE), """
                {"package": "gate-prd", "etag": "W/\\"a91c\\"", "blockThreshold": 3,
                 "checks": [{"code": "DropTableWarn", "kind": "BUILTIN", "severity": 4}],
                 "exceptions": [{"check": "DropTableWarn", "changeset": "SUP-1", "expiresAt": "2099-01-01T00:00:00Z"}]}
                """);
        PolicySource.Loaded loaded = PolicySource.load(project, false);
        assertEquals(PolicySource.PROJECT_FILE, loaded.origin());
        assertEquals("gate-prd", loaded.policies().name());
        assertEquals("the file keeps its own threshold", 3, loaded.policies().blockThreshold());
        assertEquals(1, loaded.policies().toExceptions().size());

        Files.writeString(project.resolve(PolicySource.PROJECT_FILE), "{ not json");
        PolicySource.Loaded broken = PolicySource.load(project, false);
        assertEquals("default", broken.policies().name());
        assertNotNull(broken.problem());
    }

    private static Path seedDirectory() {
        String root = System.getProperty("lqm.repositoryRoot");
        Path base = root == null ? Path.of("..") : Path.of(root);
        return base.resolve("lqm-api/src/main/resources/db/changelog/seed");
    }
}

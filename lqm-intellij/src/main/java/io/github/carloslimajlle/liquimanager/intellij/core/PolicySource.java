package io.github.carloslimajlle.liquimanager.intellij.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import io.github.carloslimajlle.liquimanager.client.EffectivePolicies;
import io.github.carloslimajlle.liquimanager.policy.Severity;

/**
 * Which policy package the editor judges a changelog with.
 *
 * <p>In this first stage the plugin talks to no server. It uses, in order:
 * <ol>
 *   <li>{@code .lqm/policies.json} at the project root, when the team keeps one: the answer of
 *       {@code GET /policies/effective}, saved as it came, so the editor applies the project's own package;</li>
 *   <li>otherwise the {@code default} package the server seeds (seed/003 and seed/006 in lqm-api), embedded in the
 *       plugin. {@code DefaultPoliciesTest} fails if the two drift apart.</li>
 * </ol>
 * The file format is the server's on purpose: the next stage fetches the same document and caches it there.
 */
public final class PolicySource {

    /** Where a project keeps its own package, relative to the project root. */
    public static final String PROJECT_FILE = ".lqm/policies.json";

    private static final String DEFAULT_RESOURCE = "/lqm/default-policies.json";

    private static final ObjectMapper JSON = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /**
     * The package in use and where it came from.
     *
     * @param origin  shown to the developer: which package judged the file
     * @param problem why the project file was set aside, or null
     */
    public record Loaded(EffectivePolicies policies, String origin, String problem) {
    }

    private PolicySource() {
    }

    /**
     * The package for a project rooted at {@code projectRoot} (null when unknown), for an environment that is, or is
     * not, production. The embedded package uses the server's default thresholds; a project file keeps its own.
     */
    public static Loaded load(Path projectRoot, boolean production) {
        String problem = null;
        if (projectRoot != null) {
            Path file = projectRoot.resolve(PROJECT_FILE);
            if (Files.isRegularFile(file)) {
                try (InputStream in = Files.newInputStream(file)) {
                    EffectivePolicies policies = JSON.readValue(in, EffectivePolicies.class);
                    Severity.validate(policies.blockThreshold());
                    return new Loaded(policies, PROJECT_FILE, null);
                } catch (IOException | RuntimeException e) {
                    problem = PROJECT_FILE + " não pôde ser lido (" + rootMessage(e) + "); usando o pacote padrão";
                }
            }
        }
        EffectivePolicies embedded = embedded();
        int threshold = production ? Severity.BLOCK_THRESHOLD_PROD : Severity.BLOCK_THRESHOLD_NONPROD;
        return new Loaded(new EffectivePolicies(embedded.name(), embedded.etag(), threshold, embedded.checks(),
                embedded.exceptions()), "pacote padrão do LiquiManager", problem);
    }

    /** The {@code default} package as the plugin ships it. */
    public static EffectivePolicies embedded() {
        try (InputStream in = PolicySource.class.getResourceAsStream(DEFAULT_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException(DEFAULT_RESOURCE + " is missing from the plugin");
            }
            return JSON.readValue(in, EffectivePolicies.class);
        } catch (IOException e) {
            throw new IllegalStateException("cannot read " + DEFAULT_RESOURCE, e);
        }
    }

    private static String rootMessage(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = root.getMessage() == null ? root.getClass().getSimpleName() : root.getMessage();
        int newline = message.indexOf('\n');
        return newline < 0 ? message : message.substring(0, newline);
    }
}

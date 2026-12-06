package io.github.carloslimajlle.liquimanager.intellij.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import io.github.carloslimajlle.liquimanager.client.EffectivePolicies;
import io.github.carloslimajlle.liquimanager.policy.CheckContext;
import io.github.carloslimajlle.liquimanager.policy.EvaluationResult;
import io.github.carloslimajlle.liquimanager.policy.Finding;
import io.github.carloslimajlle.liquimanager.policy.PolicyEngine;
import io.github.carloslimajlle.liquimanager.policy.Severity;
import io.github.carloslimajlle.liquimanager.policy.SqlGeneration;
import liquibase.GlobalConfiguration;
import liquibase.ChecksumVersion;
import liquibase.Scope;
import liquibase.changelog.ChangeLogParameters;
import liquibase.changelog.ChangeSet;
import liquibase.changelog.DatabaseChangeLog;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.parser.ChangeLogParserFactory;
import liquibase.resource.CompositeResourceAccessor;
import liquibase.resource.DirectoryResourceAccessor;
import liquibase.resource.ResourceAccessor;

/**
 * Runs the policy package over a changelog as it stands in the editor.
 *
 * <p>The steps are those of the API's dry-run and of {@code lqm checks run}: liquibase-core parses the changelog, the
 * SQL of each changeset is generated for an OFFLINE database of the chosen dialect, and {@link PolicyEngine} judges
 * it. Nothing here opens a connection or touches the network. Every changeset in the file is judged, since the
 * editor cannot know which of them an environment has already run.
 *
 * <p>This class knows nothing of IntelliJ, so it is tested as plain Java.
 */
public final class ChangelogEvaluator {

    /** The dialects an offline database can be opened for; the same list the API's dry-run accepts. */
    public static final Set<String> DIALECTS = Set.copyOf(Dialects.ALL);

    /** Liquibase keeps state in static scopes: one evaluation at a time keeps two editors from crossing. */
    private static final Object LOCK = new Object();

    /** How a finding is shown in the editor. */
    public enum Level {
        /** At or above the package's block threshold: the pipeline would stop on it. */
        BLOCKING,
        /** MAJOR or above, under the threshold: the pipeline warns. */
        WARNING,
        /** MINOR and INFO, and anything a live exception waives. */
        NOTE
    }

    /**
     * What to evaluate.
     *
     * @param text        the changelog as it stands in the editor
     * @param path        the changelog's path relative to the first of {@code roots}, as Liquibase would name it
     *                    (e.g. {@code db/changelog/work/SUP-1/001.xml}); it is the {@code filePath} of its changesets
     * @param roots       directories Liquibase resolves includes against, as on the classpath; may be empty
     * @param dialect     one of {@link #DIALECTS}
     * @param environment environment code the checks are told about (DEV, HML, PRD...)
     * @param production  turns on the stricter rules of production
     */
    public record Request(String text, String path, List<Path> roots, String dialect, String environment,
                          boolean production, EffectivePolicies policies) {

        public Request {
            roots = roots == null ? List.of() : List.copyOf(roots);
        }
    }

    /**
     * One finding about the file being evaluated.
     *
     * @param changesetId     null for a finding about the changelog as a whole
     * @param changesetAuthor the author of that changeset; may be null or empty
     */
    public record Item(String checkCode, int severity, Level level, String message, String changesetId,
                       String changesetAuthor) {

        /** The line shown in the editor. User-facing text: pt-BR. */
        public String describe(String environment) {
            StringBuilder out = new StringBuilder("LiquiManager · ").append(Severity.label(severity)).append(" · ")
                    .append(checkCode).append(": ").append(message);
            if (level == Level.BLOCKING) {
                out.append(" (bloqueia o deploy em ").append(environment).append(')');
            }
            return out.toString();
        }
    }

    /**
     * The result for one file.
     *
     * @param items      findings about this file only; findings about files it includes are left to those files
     * @param changesets how many changesets the changelog holds, includes counted
     * @param gate       PASSED, WARNED or BLOCKED for the whole changelog, as the pipeline would compute it
     * @param error      why the changelog could not be evaluated, or null
     * @param own        the changesets declared in this file, with the checksum Liquibase computes for them now: what the
     *                   server compares with what ran
     */
    public record Evaluation(List<Item> items, int changesets, String gate, String error, List<LqmApi.ChangesetRef> own) {

        public Evaluation {
            items = items == null ? List.of() : List.copyOf(items);
            own = own == null ? List.of() : List.copyOf(own);
        }

        public Evaluation(List<Item> items, int changesets, String gate, String error) {
            this(items, changesets, gate, error, List.of());
        }

        static Evaluation failed(String error) {
            return new Evaluation(List.of(), 0, null, error);
        }

        public boolean failed() {
            return error != null;
        }
    }

    private ChangelogEvaluator() {
    }

    public static Evaluation evaluate(Request request) {
        String dialect = request.dialect() == null ? "mssql" : request.dialect().toLowerCase(Locale.ROOT);
        if (!DIALECTS.contains(dialect)) {
            return Evaluation.failed("dialeto não suportado: " + request.dialect());
        }
        synchronized (LOCK) {
            Thread thread = Thread.currentThread();
            ClassLoader previous = thread.getContextClassLoader();
            // Liquibase finds its parsers, databases and generators through ServiceLoader on the context class
            // loader. In an IDE that is the platform's, which does not see the plugin's jars.
            ClassLoader own = ChangelogEvaluator.class.getClassLoader();
            thread.setContextClassLoader(own);
            try {
                Map<String, Object> scope = new HashMap<>();
                scope.put(Scope.Attr.classLoader.name(), own);
                // The same path in two source roots (main and test resources) is the developer's layout, not an error.
                scope.put(GlobalConfiguration.DUPLICATE_FILE_MODE.getKey(), GlobalConfiguration.DuplicateFileMode.SILENT);
                // Nothing runs a Liquibase command here, but the editor must never be the one to send telemetry.
                scope.put("liquibase.analytics.enabled", Boolean.FALSE);
                return Scope.child(scope, () -> run(request, dialect));
            } catch (Exception | LinkageError e) {
                return Evaluation.failed(rootMessage(e));
            } finally {
                thread.setContextClassLoader(previous);
            }
        }
    }

    private static Evaluation run(Request request, String dialect) throws Exception {
        List<ResourceAccessor> disk = new ArrayList<>();
        for (Path root : request.roots()) {
            if (Files.isDirectory(root)) {
                disk.add(new DirectoryResourceAccessor(root));
            }
        }
        String path = OverlayResourceAccessor.normalize(request.path());
        try (OverlayResourceAccessor accessor = new OverlayResourceAccessor(path, request.text(),
                new CompositeResourceAccessor(disk))) {
            Database database = DatabaseFactory.getInstance().openDatabase(
                    "offline:" + dialect, null, null, null, null, null, null, accessor);
            try {
                DatabaseChangeLog changelog = ChangeLogParserFactory.getInstance().getParser(path, accessor)
                        .parse(path, new ChangeLogParameters(database), accessor);
                List<ChangeSet> changeSets = new ArrayList<>(changelog.getChangeSets());

                Map<ChangeSet, List<String>> sql = new IdentityHashMap<>();
                CheckContext context = new CheckContext(changelog, changeSets, database,
                        changeSet -> sql.computeIfAbsent(changeSet, c -> SqlGeneration.of(c, database)),
                        Optional.empty(), environment(request), request.production());

                EffectivePolicies policies = request.policies();
                EvaluationResult result = PolicyEngine.withBuiltins().evaluate(context, policies.toPackage(),
                        policies.toExceptions(), Instant.now());

                List<Item> items = new ArrayList<>();
                for (Finding finding : result.findings()) {
                    toItem(finding, path, policies.blockThreshold(), result.suppressed().contains(finding))
                            .ifPresent(items::add);
                }
                List<LqmApi.ChangesetRef> own = Scope.child(Map.of(Scope.Attr.resourceAccessor.name(), (Object) accessor),
                        () -> checksums(changeSets, path));
                return new Evaluation(items, changeSets.size(), result.gate().name(), null, own);
            } finally {
                closeQuietly(database);
            }
        }
    }

    /**
     * The changesets this file declares, each with its checksum as Liquibase computes it for the text in the editor. A checksum that
     * cannot be computed (a sqlFile that is not there yet) leaves the changeset out of the comparison rather than failing it.
     */
    private static List<LqmApi.ChangesetRef> checksums(List<ChangeSet> changeSets, String path) {
        List<LqmApi.ChangesetRef> out = new ArrayList<>();
        for (ChangeSet changeSet : changeSets) {
            if (!path.equals(OverlayResourceAccessor.normalize(changeSet.getFilePath()))) {
                continue;
            }
            String checksum;
            try {
                checksum = changeSet.generateCheckSum(ChecksumVersion.latest()).toString();
            } catch (RuntimeException e) {
                checksum = null;
            }
            out.add(new LqmApi.ChangesetRef(changeSet.getId(), changeSet.getAuthor(), path, checksum));
        }
        return out;
    }

    /** The finding as this file shows it; empty when it belongs to another file the changelog includes. */
    private static Optional<Item> toItem(Finding finding, String path, int threshold, boolean waived) {
        Level level = waived ? Level.NOTE
                : finding.severity() >= threshold ? Level.BLOCKING
                : finding.severity() >= Severity.MAJOR ? Level.WARNING
                : Level.NOTE;
        String message = waived ? finding.message() + " (isento por exceção)" : finding.message();
        String key = finding.changesetKey();
        if (key == null || key.isBlank()) {
            return Optional.of(new Item(finding.checkCode(), finding.severity(), level, message, null, null));
        }
        // id::author::filePath. The file path is last and the id first; the author is what lies between.
        int last = key.lastIndexOf("::");
        int first = key.indexOf("::");
        if (last < 0 || first == last) {
            return Optional.of(new Item(finding.checkCode(), finding.severity(), level, message, key, null));
        }
        String filePath = key.substring(last + 2);
        if (!OverlayResourceAccessor.normalize(filePath).equals(path)) {
            return Optional.empty();
        }
        return Optional.of(new Item(finding.checkCode(), finding.severity(), level, message,
                key.substring(0, first), key.substring(first + 2, last)));
    }

    private static String environment(Request request) {
        String env = request.environment();
        return env == null || env.isBlank() ? "DEV" : env.trim().toUpperCase(Locale.ROOT);
    }

    private static void closeQuietly(Database database) {
        try {
            database.close();
        } catch (Exception | LinkageError ignored) {
            // an offline database holds nothing worth reporting a failure to close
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

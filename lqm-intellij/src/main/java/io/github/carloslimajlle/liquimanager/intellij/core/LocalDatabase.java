package io.github.carloslimajlle.liquimanager.intellij.core;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import liquibase.GlobalConfiguration;
import liquibase.Scope;
import liquibase.command.CommandScope;
import liquibase.resource.CompositeResourceAccessor;
import liquibase.resource.DirectoryResourceAccessor;
import liquibase.resource.ResourceAccessor;

/**
 * Liquibase against the developer's OWN database, from the IDE: to try a changeset before the merge request, the way the pipeline will
 * run it. Never against a shared one: only a database on this machine, and never one LiquiManager knows as an environment's connection.
 * What runs in DEV, HML and PRD runs in the pipeline.
 */
public final class LocalDatabase {

    /** What the developer asks for. */
    public enum Command {
        UPDATE("update", "Aplicar no banco local"),
        UPDATE_SQL("updateSql", "Ver o SQL que seria aplicado"),
        ROLLBACK_ONE("rollbackCount", "Desfazer o último changeset"),
        STATUS("status", "Ver o que falta aplicar");

        final String liquibase;
        public final String label;

        Command(String liquibase, String label) {
            this.liquibase = liquibase;
            this.label = label;
        }

        /** Whether it writes to the database. */
        public boolean writes() {
            return this == UPDATE || this == ROLLBACK_ONE;
        }
    }

    /**
     * @param url       JDBC URL of the local database
     * @param changelog the changelog to run, relative to one of {@code roots} (normally the master changelog)
     * @param roots     where changelogs are read from: the module's source and resource roots, as the classpath would
     * @param contexts  Liquibase contexts, or blank for all
     */
    public record Target(String url, String username, String password, String changelog, List<Path> roots, String contexts) {
    }

    public record Outcome(boolean ok, String output) {
    }

    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "::1", "[::1]", "0:0:0:0:0:0:0:1");
    private static final Pattern HOST = Pattern.compile("^jdbc:[a-z0-9]+(?::[a-z]+)*:(?:@//|@|//)(\\[[^\\]]+\\]|[^:/;?\\\\,]+)", Pattern.CASE_INSENSITIVE);
    private static final Object LOCK = new Object();

    private LocalDatabase() {
    }

    /**
     * Why the plugin will not touch this database, or empty when it may. {@code shared} are the JDBC URLs of the connections the
     * LiquiManager knows (an environment's databases); empty when the developer is not signed in.
     */
    public static Optional<String> refusal(String url, Collection<String> shared) {
        if (url == null || url.isBlank()) {
            return Optional.of("informe a URL JDBC do banco local em Settings → Tools → LiquiManager");
        }
        String host = host(url);
        if (host == null) {
            return Optional.of("não foi possível ler o host da URL " + url + "; o plugin só aplica em bancos deste computador");
        }
        if (!LOOPBACK.contains(host.toLowerCase(Locale.ROOT)) && !host.startsWith("127.")) {
            return Optional.of("o host " + host + " não é este computador. O plugin só aplica em banco local (localhost); "
                    + "DEV, HML e PRD recebem as mudanças pela esteira");
        }
        String wanted = normalize(url);
        for (String known : shared) {
            if (normalize(known).equals(wanted)) {
                return Optional.of("este banco está cadastrado no LiquiManager como conexão de um ambiente: só a esteira aplica nele");
            }
        }
        return Optional.empty();
    }

    /** The host of a JDBC URL, or null when it cannot be read. */
    static String host(String url) {
        Matcher m = HOST.matcher(url.trim());
        if (!m.find()) {
            return null;
        }
        String host = m.group(1);
        // SQL Server names an instance after a backslash: localhost\SQLEXPRESS
        int slash = host.indexOf('\\');
        return slash > 0 ? host.substring(0, slash) : host;
    }

    private static String normalize(String url) {
        return url.trim().toLowerCase(Locale.ROOT).replace("127.0.0.1", "localhost").replaceAll("/+$", "");
    }

    /** Runs the command. Serialized: Liquibase keeps process-wide state, and the editor's evaluation shares it. */
    public static Outcome run(Command command, Target target) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        synchronized (LOCK) {
            Thread thread = Thread.currentThread();
            ClassLoader previous = thread.getContextClassLoader();
            ClassLoader own = LocalDatabase.class.getClassLoader();
            thread.setContextClassLoader(own);
            try {
                List<ResourceAccessor> roots = new ArrayList<>();
                for (Path root : target.roots()) {
                    if (Files.isDirectory(root)) {
                        roots.add(new DirectoryResourceAccessor(root));
                    }
                }
                try (CompositeResourceAccessor accessor = new CompositeResourceAccessor(roots)) {
                    Map<String, Object> scope = new HashMap<>();
                    scope.put(Scope.Attr.classLoader.name(), own);
                    scope.put(Scope.Attr.resourceAccessor.name(), accessor);
                    scope.put(GlobalConfiguration.DUPLICATE_FILE_MODE.getKey(), GlobalConfiguration.DuplicateFileMode.SILENT);
                    scope.put("liquibase.analytics.enabled", Boolean.FALSE);
                    Scope.child(scope, () -> execute(command, target, out));
                }
                return new Outcome(true, out.toString(StandardCharsets.UTF_8));
            } catch (Exception | LinkageError e) {
                String before = out.toString(StandardCharsets.UTF_8);
                return new Outcome(false, (before.isBlank() ? "" : before + "\n") + "Falhou: " + rootMessage(e));
            } finally {
                thread.setContextClassLoader(previous);
            }
        }
    }

    private static void execute(Command command, Target target, OutputStream out) throws Exception {
        CommandScope scope = new CommandScope(command.liquibase)
                .addArgumentValue("url", target.url())
                .addArgumentValue("changelogFile", OverlayResourceAccessor.normalize(target.changelog()));
        if (target.username() != null && !target.username().isBlank()) {
            scope.addArgumentValue("username", target.username());
        }
        if (target.password() != null && !target.password().isEmpty()) {
            scope.addArgumentValue("password", target.password());
        }
        if (target.contexts() != null && !target.contexts().isBlank()) {
            scope.addArgumentValue("contextFilter", target.contexts().trim());
        }
        if (command == Command.ROLLBACK_ONE) {
            scope.addArgumentValue("count", 1);
        }
        if (command == Command.STATUS) {
            scope.addArgumentValue("verbose", true);
        }
        scope.setOutput(out);
        scope.execute();
        if (command.writes()) {
            out.write(("\n" + (command == Command.UPDATE ? "Update" : "Rollback") + " concluído em " + target.url() + "\n").getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String rootMessage(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = root.getMessage() == null ? root.getClass().getSimpleName() : root.getMessage();
        return e == root || e.getMessage() == null ? message : e.getMessage() + (e.getMessage().contains(message) ? "" : " (" + message + ")");
    }
}

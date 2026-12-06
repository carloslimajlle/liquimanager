package io.github.carloslimajlle.liquimanager.intellij;

import java.util.List;

/**
 * Whether the libraries the plugin ships with are on its class path. Installing the plugin's own jar instead of the
 * distribution zip leaves them out, and every evaluation would then fail with a NoClassDefFoundError deep in the IDE's
 * log while the editor shows nothing. This lets the editor and the settings page say so instead.
 */
final class LqmInstall {

    /** One class from each library the evaluation needs. */
    private static final List<String> PROBES = List.of(
            "liquibase.Scope",
            "io.github.carloslimajlle.liquimanager.policy.PolicyEngine",
            "io.github.carloslimajlle.liquimanager.client.EffectivePolicies",
            "com.fasterxml.jackson.databind.ObjectMapper",
            "com.fasterxml.jackson.datatype.jsr310.JavaTimeModule");

    private static volatile String problem;
    private static volatile boolean checked;

    private LqmInstall() {
    }

    /** Why the plugin cannot evaluate anything, or null when it is installed whole. */
    static String problem() {
        if (!checked) {
            problem = probe();
            checked = true;
        }
        return problem;
    }

    private static String probe() {
        ClassLoader loader = LqmInstall.class.getClassLoader();
        for (String name : PROBES) {
            try {
                Class.forName(name, false, loader);
            } catch (ClassNotFoundException | LinkageError e) {
                return "o plugin foi instalado sem as bibliotecas que o acompanham (falta " + name + "). "
                        + "Instale o zip lqm-intellij-<versão>.zip, não o .jar: Settings → Plugins → ⚙ → Install Plugin from Disk.";
            }
        }
        return null;
    }
}

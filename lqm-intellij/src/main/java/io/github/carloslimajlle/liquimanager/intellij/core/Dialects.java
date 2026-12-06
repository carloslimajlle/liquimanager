package io.github.carloslimajlle.liquimanager.intellij.core;

import java.util.List;

/**
 * The databases the SQL is generated for. Kept apart from {@link ChangelogEvaluator}, which pulls in Liquibase: the
 * settings page lists these and has to open even when Liquibase cannot be loaded.
 */
public final class Dialects {

    /** In the order the settings page shows them. */
    public static final List<String> ALL = List.of("mssql", "mysql", "oracle", "postgresql");

    private Dialects() {
    }
}

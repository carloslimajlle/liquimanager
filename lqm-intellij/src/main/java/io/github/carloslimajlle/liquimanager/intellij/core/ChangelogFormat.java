package io.github.carloslimajlle.liquimanager.intellij.core;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The Liquibase changelog formats the plugin understands, and how to tell a changelog from any other file with the
 * same extension.
 *
 * <p>The extension alone is not enough: a project is full of XML and YAML that are not changelogs (pom.xml,
 * application.yml). Only the content says it, and it has to say it cheaply, because this runs for every file the
 * editor opens.
 */
public enum ChangelogFormat {
    XML,
    YAML,
    JSON,
    SQL;

    /** How far into the file the marker is looked for: a changelog declares itself at the top. */
    private static final int HEAD = 4096;

    private static final Pattern XML_ROOT = Pattern.compile("<(?:[\\w-]+:)?databaseChangeLog\\b");
    private static final Pattern YAML_ROOT = Pattern.compile("(?m)^\\s*databaseChangeLog\\s*:");
    private static final Pattern JSON_ROOT = Pattern.compile("\"databaseChangeLog\"\\s*:");
    /** Liquibase's own rule for formatted SQL: the first line says so. */
    private static final Pattern SQL_HEADER = Pattern.compile("^\\uFEFF?\\s*--\\s*liquibase\\s+formatted\\s+sql", Pattern.CASE_INSENSITIVE);

    /** The format of {@code fileName} when {@code text} is a Liquibase changelog; empty for any other file. */
    public static Optional<ChangelogFormat> detect(String fileName, CharSequence text) {
        if (fileName == null || text == null) {
            return Optional.empty();
        }
        String name = fileName.toLowerCase(Locale.ROOT);
        String head = text.subSequence(0, Math.min(text.length(), HEAD)).toString();
        if (name.endsWith(".xml")) {
            return XML_ROOT.matcher(head).find() ? Optional.of(XML) : Optional.empty();
        }
        if (name.endsWith(".yaml") || name.endsWith(".yml")) {
            return YAML_ROOT.matcher(head).find() ? Optional.of(YAML) : Optional.empty();
        }
        if (name.endsWith(".json")) {
            return JSON_ROOT.matcher(head).find() ? Optional.of(JSON) : Optional.empty();
        }
        if (name.endsWith(".sql")) {
            return SQL_HEADER.matcher(head).find() ? Optional.of(SQL) : Optional.empty();
        }
        return Optional.empty();
    }
}

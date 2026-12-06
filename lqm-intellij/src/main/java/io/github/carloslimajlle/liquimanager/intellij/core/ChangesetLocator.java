package io.github.carloslimajlle.liquimanager.intellij.core;

import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where a changeset is declared in the text of its changelog, so a finding can be underlined on it.
 *
 * <p>The checks name a changeset by its identity ({@code id::author::filePath}), not by a position: Liquibase's
 * parsed model keeps no offsets. This looks the declaration up again in the text, by format. It is a text search, not
 * a parser, on purpose: it has to work on a buffer that is half typed, where a parser would give up.
 */
public final class ChangesetLocator {

    /** A range of the text, {@code end} exclusive. */
    public record Span(int start, int end) {
    }

    private static final Pattern XML_CHANGESET = Pattern.compile("<(?:[\\w-]+:)?changeSet\\b([^>]*)>", Pattern.DOTALL);
    private static final Pattern XML_ATTRIBUTE = Pattern.compile("\\b(id|author)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')");

    private static final Pattern YAML_CHANGESET = Pattern.compile("(?m)^[ \\t-]*changeSet\\s*:");
    private static final Pattern YAML_ID = Pattern.compile("(?m)^[ \\t-]*id\\s*:\\s*(.*)$");
    private static final Pattern YAML_AUTHOR = Pattern.compile("(?m)^[ \\t-]*author\\s*:\\s*(.*)$");

    private static final Pattern JSON_CHANGESET = Pattern.compile("\"changeSet\"\\s*:");
    private static final Pattern JSON_ID = Pattern.compile("\"id\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern JSON_AUTHOR = Pattern.compile("\"author\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    /** {@code --changeset author:id}, where either side may be quoted to hold spaces. */
    private static final Pattern SQL_CHANGESET = Pattern.compile(
            "(?im)^[ \\t]*--[ \\t]*changeset[ \\t]+(?:\"([^\"]+)\"|([^:\\s]+)):(?:\"([^\"]+)\"|(\\S+))");

    private ChangesetLocator() {
    }

    /** The declaration of changeset {@code id} by {@code author}; empty when the text no longer has it. */
    public static Optional<Span> locate(ChangelogFormat format, String text, String id, String author) {
        if (format == null || text == null || id == null) {
            return Optional.empty();
        }
        return switch (format) {
            case XML -> xml(text, id, author);
            case YAML -> blocks(text, YAML_CHANGESET, id, author, ChangesetLocator::yamlValue);
            case JSON -> blocks(text, JSON_CHANGESET, id, author, ChangesetLocator::jsonValue);
            case SQL -> sql(text, id, author);
        };
    }

    /** The first line of a file, for findings about the changelog as a whole. */
    public static Span firstLine(String text) {
        return lineAt(text, 0);
    }

    private static Optional<Span> xml(String text, String id, String author) {
        Matcher tag = XML_CHANGESET.matcher(text);
        while (tag.find()) {
            String foundId = null;
            String foundAuthor = null;
            Matcher attribute = XML_ATTRIBUTE.matcher(tag.group(1));
            while (attribute.find()) {
                String value = attribute.group(2) != null ? attribute.group(2) : attribute.group(3);
                if (attribute.group(1).equals("id")) {
                    foundId = unescapeXml(value);
                } else {
                    foundAuthor = unescapeXml(value);
                }
            }
            if (id.equals(foundId) && sameAuthor(author, foundAuthor)) {
                // The opening tag can spread over many lines of attributes; its first line is enough to point at.
                return Optional.of(clipToLine(text, tag.start(), tag.end()));
            }
        }
        return Optional.empty();
    }

    private interface ValueReader {
        String read(Pattern pattern, String block);
    }

    /** YAML and JSON: each {@code changeSet} key opens a block that runs up to the next one. */
    private static Optional<Span> blocks(String text, Pattern opener, String id, String author, ValueReader reader) {
        Matcher open = opener.matcher(text);
        if (!open.find()) {
            return Optional.empty();
        }
        while (true) {
            int start = open.start();
            int from = open.end();
            boolean more = open.find();
            int end = more ? open.start() : text.length();
            String block = text.substring(from, end);
            if (id.equals(reader.read(idPattern(opener), block))
                    && sameAuthor(author, reader.read(authorPattern(opener), block))) {
                return Optional.of(lineAt(text, start));
            }
            if (!more) {
                return Optional.empty();
            }
        }
    }

    private static Pattern idPattern(Pattern opener) {
        return opener == YAML_CHANGESET ? YAML_ID : JSON_ID;
    }

    private static Pattern authorPattern(Pattern opener) {
        return opener == YAML_CHANGESET ? YAML_AUTHOR : JSON_AUTHOR;
    }

    private static String yamlValue(Pattern pattern, String block) {
        Matcher m = pattern.matcher(block);
        if (!m.find()) {
            return null;
        }
        String value = m.group(1).trim();
        if (value.startsWith("\"") || value.startsWith("'")) {
            char quote = value.charAt(0);
            int close = value.indexOf(quote, 1);
            return close > 0 ? value.substring(1, close) : value.substring(1);
        }
        int comment = value.indexOf(" #");
        return (comment >= 0 ? value.substring(0, comment) : value).trim();
    }

    private static String jsonValue(Pattern pattern, String block) {
        Matcher m = pattern.matcher(block);
        return m.find() ? m.group(1).replace("\\\"", "\"").replace("\\\\", "\\") : null;
    }

    private static Optional<Span> sql(String text, String id, String author) {
        Matcher m = SQL_CHANGESET.matcher(text);
        while (m.find()) {
            String foundAuthor = m.group(1) != null ? m.group(1) : m.group(2);
            String foundId = m.group(3) != null ? m.group(3) : m.group(4);
            if (id.equals(foundId) && sameAuthor(author, foundAuthor)) {
                return Optional.of(lineAt(text, m.start()));
            }
        }
        return Optional.empty();
    }

    /** A changeset with no author in the file is named with a null or empty one by Liquibase. */
    private static boolean sameAuthor(String expected, String found) {
        String a = expected == null ? "" : expected;
        String b = found == null ? "" : found;
        return Objects.equals(a, b);
    }

    /** From {@code start} to the end of its line, without going past {@code limit}. */
    private static Span clipToLine(String text, int start, int limit) {
        int newline = text.indexOf('\n', start);
        int end = newline < 0 ? limit : Math.min(newline, limit);
        return new Span(start, trimEnd(text, start, end));
    }

    /** The line holding {@code offset}, from its first non-blank character. */
    private static Span lineAt(String text, int offset) {
        int lineStart = text.lastIndexOf('\n', Math.max(0, offset - 1)) + 1;
        if (offset == 0) {
            lineStart = 0;
        }
        int start = Math.max(lineStart, offset);
        while (start < text.length() && (text.charAt(start) == ' ' || text.charAt(start) == '\t')) {
            start++;
        }
        int newline = text.indexOf('\n', start);
        int end = newline < 0 ? text.length() : newline;
        return new Span(start, trimEnd(text, start, end));
    }

    private static int trimEnd(String text, int start, int end) {
        while (end > start && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }
        return end == start ? Math.min(text.length(), start + 1) : end;
    }

    private static String unescapeXml(String value) {
        return value.replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&amp;", "&");
    }
}

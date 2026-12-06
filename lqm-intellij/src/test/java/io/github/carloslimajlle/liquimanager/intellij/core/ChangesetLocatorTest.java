package io.github.carloslimajlle.liquimanager.intellij.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ChangesetLocatorTest {

    private static String at(String text, ChangesetLocator.Span span) {
        return text.substring(span.start(), span.end());
    }

    @Test
    public void xmlPointsAtTheOpeningTagOfTheRightChangeset() {
        String text = """
                <databaseChangeLog>
                    <changeSet id="1" author="ana">
                        <sql>select 1</sql>
                    </changeSet>
                    <changeSet author='bia' id='2'
                               context="dev">
                        <sql>select 2</sql>
                    </changeSet>
                </databaseChangeLog>
                """;
        assertEquals("<changeSet id=\"1\" author=\"ana\">",
                at(text, ChangesetLocator.locate(ChangelogFormat.XML, text, "1", "ana").orElseThrow()));
        // A tag spread over several lines is pointed at by its first line.
        assertEquals("<changeSet author='bia' id='2'",
                at(text, ChangesetLocator.locate(ChangelogFormat.XML, text, "2", "bia").orElseThrow()));
    }

    @Test
    public void theAuthorTellsApartTwoChangesetsWithTheSameId() {
        String text = "<changeSet id=\"1\" author=\"ana\"/>\n<changeSet id=\"1\" author=\"bia\"/>";
        ChangesetLocator.Span span = ChangesetLocator.locate(ChangelogFormat.XML, text, "1", "bia").orElseThrow();
        assertTrue(span.start() > 0);
    }

    @Test
    public void yamlPointsAtTheChangeSetKey() {
        String text = """
                databaseChangeLog:
                  - changeSet:
                      id: "1"
                      author: ana
                      changes:
                        - sql: select 1
                  - changeSet:
                      id: 2  # second
                      author: 'bia'
                """;
        assertEquals("- changeSet:", at(text, ChangesetLocator.locate(ChangelogFormat.YAML, text, "2", "bia").orElseThrow()));
        assertEquals(text.indexOf("- changeSet:"),
                ChangesetLocator.locate(ChangelogFormat.YAML, text, "1", "ana").orElseThrow().start());
    }

    @Test
    public void jsonPointsAtTheChangeSetKey() {
        String text = """
                { "databaseChangeLog": [
                  { "changeSet": { "id": "1", "author": "ana", "changes": [] } },
                  { "changeSet": {
                      "id": "2", "author": "bia" } }
                ] }
                """;
        ChangesetLocator.Span span = ChangesetLocator.locate(ChangelogFormat.JSON, text, "2", "bia").orElseThrow();
        assertEquals("\"changeSet\": {", at(text, span));
        assertTrue(span.start() > text.indexOf("\"id\": \"1\""));
    }

    @Test
    public void formattedSqlPointsAtTheChangesetComment() {
        String text = """
                --liquibase formatted sql

                --changeset ana:1
                create table t (id int);

                -- changeset "Bia Souza":SUP-1-002 context:dev
                drop table t;
                """;
        assertEquals("--changeset ana:1", at(text, ChangesetLocator.locate(ChangelogFormat.SQL, text, "1", "ana").orElseThrow()));
        assertEquals("-- changeset \"Bia Souza\":SUP-1-002 context:dev",
                at(text, ChangesetLocator.locate(ChangelogFormat.SQL, text, "SUP-1-002", "Bia Souza").orElseThrow()));
    }

    @Test
    public void aChangesetNoLongerInTheTextIsNotFound() {
        assertTrue(ChangesetLocator.locate(ChangelogFormat.XML, "<changeSet id=\"1\" author=\"ana\"/>", "2", "ana").isEmpty());
        assertTrue(ChangesetLocator.locate(ChangelogFormat.SQL, "--changeset ana:1", "1", "bia").isEmpty());
    }

    @Test
    public void firstLineSkipsTheIndentation() {
        assertEquals("<?xml?>", at("<?xml?>\n<x/>", ChangesetLocator.firstLine("<?xml?>\n<x/>")));
    }
}

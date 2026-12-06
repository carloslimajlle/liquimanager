package io.github.carloslimajlle.liquimanager.intellij.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Optional;

import org.junit.Test;

public class ChangelogFormatTest {

    @Test
    public void recognisesEachFormatByItsContent() {
        assertEquals(Optional.of(ChangelogFormat.XML), ChangelogFormat.detect("db.changelog-master.xml",
                "<?xml version=\"1.0\"?>\n<databaseChangeLog xmlns=\"http://www.liquibase.org/xml/ns/dbchangelog\">"));
        assertEquals(Optional.of(ChangelogFormat.YAML), ChangelogFormat.detect("001.yaml", "databaseChangeLog:\n  - changeSet:"));
        assertEquals(Optional.of(ChangelogFormat.YAML), ChangelogFormat.detect("001.YML", "# comment\ndatabaseChangeLog:"));
        assertEquals(Optional.of(ChangelogFormat.JSON), ChangelogFormat.detect("001.json", "{ \"databaseChangeLog\": [] }"));
        assertEquals(Optional.of(ChangelogFormat.SQL), ChangelogFormat.detect("001.sql", "--liquibase formatted sql\n--changeset a:1"));
        assertEquals(Optional.of(ChangelogFormat.SQL), ChangelogFormat.detect("001.sql", "﻿-- Liquibase Formatted SQL\n"));
    }

    @Test
    public void aNamespacePrefixOnTheRootStillCounts() {
        assertEquals(Optional.of(ChangelogFormat.XML),
                ChangelogFormat.detect("x.xml", "<lb:databaseChangeLog xmlns:lb=\"http://www.liquibase.org/xml/ns/dbchangelog\">"));
    }

    @Test
    public void filesThatOnlyShareTheExtensionAreLeftAlone() {
        assertTrue(ChangelogFormat.detect("pom.xml", "<project><modelVersion>4.0.0</modelVersion></project>").isEmpty());
        assertTrue(ChangelogFormat.detect("application.yml", "spring:\n  liquibase:\n    change-log: x").isEmpty());
        assertTrue(ChangelogFormat.detect("query.sql", "select 1;\n-- liquibase formatted sql").isEmpty());
        assertTrue(ChangelogFormat.detect("notes.txt", "databaseChangeLog:").isEmpty());
        assertTrue(ChangelogFormat.detect(null, "x").isEmpty());
    }
}

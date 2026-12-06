package io.github.carloslimajlle.liquimanager.intellij.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import io.github.carloslimajlle.liquimanager.client.EffectivePolicies;
import io.github.carloslimajlle.liquimanager.intellij.core.ChangelogEvaluator.Evaluation;
import io.github.carloslimajlle.liquimanager.intellij.core.ChangelogEvaluator.Item;
import io.github.carloslimajlle.liquimanager.intellij.core.ChangelogEvaluator.Level;
import io.github.carloslimajlle.liquimanager.policy.Severity;

public class ChangelogEvaluatorTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static final String HEADER = """
            <?xml version="1.0" encoding="UTF-8"?>
            <databaseChangeLog xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
                               xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                               xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog
                                   http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-latest.xsd">
            """;

    private static final String CLEAN = HEADER + """
                <changeSet id="SUP-1-001-cria-cliente" author="ana">
                    <createTable tableName="cliente">
                        <column name="id" type="int"><constraints primaryKey="true"/></column>
                    </createTable>
                </changeSet>
            </databaseChangeLog>
            """;

    private static final String WITH_DELETE = HEADER + """
                <changeSet id="SUP-1-001-cria-cliente" author="ana">
                    <createTable tableName="cliente">
                        <column name="id" type="int"><constraints primaryKey="true"/></column>
                    </createTable>
                </changeSet>
                <changeSet id="SUP-1-002-limpa-cliente" author="ana">
                    <delete tableName="cliente"/>
                </changeSet>
            </databaseChangeLog>
            """;

    /** Two checks whose verdicts are known: one BLOCKER that reads the generated SQL, one MAJOR that reads the model. */
    private static EffectivePolicies twoChecks(int threshold, List<EffectivePolicies.Exception> exceptions) {
        return new EffectivePolicies("teste", null, threshold, List.of(
                new EffectivePolicies.Check("DeleteWithoutWhere", "BUILTIN", Severity.BLOCKER, Map.of(), null, null, null),
                new EffectivePolicies.Check("RollbackRequired", "BUILTIN", Severity.MAJOR, Map.of(), null, null, null)),
                exceptions);
    }

    private static Evaluation evaluate(String text, String path, List<Path> roots, EffectivePolicies policies) {
        return ChangelogEvaluator.evaluate(new ChangelogEvaluator.Request(text, path, roots, "mssql", "DEV", false, policies));
    }

    private static Optional<Item> item(Evaluation evaluation, String check) {
        return evaluation.items().stream().filter(i -> i.checkCode().equals(check)).findFirst();
    }

    @Test
    public void judgesEachChangesetWithTheSqlItWouldGenerate() {
        Evaluation evaluation = evaluate(WITH_DELETE, "db/changelog/001.xml", List.of(), twoChecks(Severity.BLOCKER, List.of()));

        assertNull(evaluation.error(), evaluation.error());
        assertEquals(2, evaluation.changesets());
        assertEquals("BLOCKED", evaluation.gate());

        Item delete = item(evaluation, "DeleteWithoutWhere").orElseThrow();
        assertEquals(Level.BLOCKING, delete.level());
        assertEquals("SUP-1-002-limpa-cliente", delete.changesetId());
        assertEquals("ana", delete.changesetAuthor());
        assertTrue(delete.describe("DEV"), delete.describe("DEV").endsWith("(bloqueia o deploy em DEV)"));

        // A delete has no automatic rollback; the createTable before it does, so only the second changeset is named.
        Item rollback = item(evaluation, "RollbackRequired").orElseThrow();
        assertEquals(Level.WARNING, rollback.level());
        assertEquals("SUP-1-002-limpa-cliente", rollback.changesetId());
        assertEquals(2, evaluation.items().size());
    }

    @Test
    public void aCleanChangelogPasses() {
        Evaluation evaluation = evaluate(CLEAN, "db/changelog/001.xml", List.of(), twoChecks(Severity.BLOCKER, List.of()));
        assertNull(evaluation.error());
        assertEquals("PASSED", evaluation.gate());
        assertTrue(evaluation.items().isEmpty());
    }

    @Test
    public void theEditorBufferWinsOverTheFileOnDisk() throws IOException {
        Path root = folder.newFolder("resources").toPath();
        write(root.resolve("db/changelog/001.xml"), CLEAN);

        Evaluation evaluation = evaluate(WITH_DELETE, "db/changelog/001.xml", List.of(root), twoChecks(Severity.BLOCKER, List.of()));

        assertNull(evaluation.error());
        assertEquals(2, evaluation.changesets());
        assertTrue(item(evaluation, "DeleteWithoutWhere").isPresent());
    }

    @Test
    public void findingsOfAnIncludedFileStayInThatFile() throws IOException {
        Path root = folder.newFolder("resources").toPath();
        write(root.resolve("db/changelog/work/SUP-1/001.xml"), WITH_DELETE);
        String master = HEADER + """
                    <include file="work/SUP-1/001.xml" relativeToChangelogFile="true"/>
                </databaseChangeLog>
                """;
        write(root.resolve("db/changelog/db.changelog-master.xml"), master);

        Evaluation ofMaster = evaluate(master, "db/changelog/db.changelog-master.xml", List.of(root),
                twoChecks(Severity.BLOCKER, List.of()));
        assertNull(ofMaster.error(), ofMaster.error());
        assertEquals("the include is followed", 2, ofMaster.changesets());
        assertEquals("BLOCKED", ofMaster.gate());
        assertTrue("the master itself declares nothing to underline", ofMaster.items().isEmpty());

        Evaluation ofInclude = evaluate(Files.readString(root.resolve("db/changelog/work/SUP-1/001.xml")),
                "db/changelog/work/SUP-1/001.xml", List.of(root), twoChecks(Severity.BLOCKER, List.of()));
        assertTrue(item(ofInclude, "DeleteWithoutWhere").isPresent());
    }

    @Test
    public void yamlAndFormattedSqlAreJudgedTheSameWay() {
        String yaml = """
                databaseChangeLog:
                  - changeSet:
                      id: SUP-1-002
                      author: ana
                      changes:
                        - delete:
                            tableName: cliente
                """;
        Evaluation ofYaml = evaluate(yaml, "db/001.yaml", List.of(), twoChecks(Severity.BLOCKER, List.of()));
        assertNull(ofYaml.error(), ofYaml.error());
        assertEquals("SUP-1-002", item(ofYaml, "DeleteWithoutWhere").orElseThrow().changesetId());

        String sql = """
                --liquibase formatted sql

                --changeset ana:SUP-1-002
                delete from cliente;
                --rollback select 1;
                """;
        Evaluation ofSql = evaluate(sql, "db/001.sql", List.of(), twoChecks(Severity.BLOCKER, List.of()));
        assertNull(ofSql.error(), ofSql.error());
        assertEquals("SUP-1-002", item(ofSql, "DeleteWithoutWhere").orElseThrow().changesetId());
        assertTrue("the explicit rollback counts", item(ofSql, "RollbackRequired").isEmpty());
    }

    @Test
    public void theThresholdDecidesWhatBlocks() {
        Evaluation evaluation = evaluate(WITH_DELETE, "x.xml", List.of(), twoChecks(Severity.CRITICAL - 1, List.of()));
        assertEquals("MAJOR is now at the threshold", Level.BLOCKING, item(evaluation, "RollbackRequired").orElseThrow().level());
    }

    @Test
    public void aLiveExceptionWaivesTheFinding() {
        EffectivePolicies waived = twoChecks(Severity.BLOCKER, List.of(new EffectivePolicies.Exception(
                "DeleteWithoutWhere", "SUP-1-002-limpa-cliente", Instant.now().plus(1, ChronoUnit.DAYS))));
        Item delete = item(evaluate(WITH_DELETE, "x.xml", List.of(), waived), "DeleteWithoutWhere").orElseThrow();
        assertEquals(Level.NOTE, delete.level());
        assertTrue(delete.message().endsWith("(isento por exceção)"));
    }

    @Test
    public void theDefaultPackageRunsAndBlocksMoreInProduction() {
        String dropTable = HEADER + """
                    <changeSet id="SUP-1-003-remove-legado" author="ana">
                        <comment>remove a tabela legada</comment>
                        <dropTable tableName="legado"/>
                        <rollback><sql>select 1</sql></rollback>
                    </changeSet>
                </databaseChangeLog>
                """;
        Evaluation dev = ChangelogEvaluator.evaluate(new ChangelogEvaluator.Request(dropTable, "x.xml", List.of(), "mssql",
                "DEV", false, PolicySource.load(null, false).policies()));
        Evaluation prd = ChangelogEvaluator.evaluate(new ChangelogEvaluator.Request(dropTable, "x.xml", List.of(), "mssql",
                "PRD", true, PolicySource.load(null, true).policies()));

        assertNull(dev.error(), dev.error());
        assertEquals("CRITICAL is under BLOCKER", Level.WARNING, item(dev, "DropTableWarn").orElseThrow().level());
        assertEquals("CRITICAL is the production threshold", Level.BLOCKING, item(prd, "DropTableWarn").orElseThrow().level());
    }

    @Test
    public void aChangelogThatDoesNotParseSaysWhy() {
        Evaluation evaluation = evaluate(HEADER + "<changeSet id=\"1\" author=\"a\"><nonsense/></changeSet></databaseChangeLog>",
                "x.xml", List.of(), twoChecks(Severity.BLOCKER, List.of()));
        assertTrue(evaluation.failed());
        assertNotNull(evaluation.error());
        assertFalse(evaluation.error().isBlank());
    }

    /** Liquibase validates XML against its schema; without xsi:schemaLocation the pipeline fails, and so does the editor. */
    @Test
    public void whatLiquibaseRejectsIsReportedNotHidden() {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <databaseChangeLog xmlns="http://www.liquibase.org/xml/ns/dbchangelog">
                    <changeSet id="1" author="a"><delete tableName="t"/></changeSet>
                </databaseChangeLog>
                """;
        Evaluation evaluation = evaluate(xml, "x.xml", List.of(), twoChecks(Severity.BLOCKER, List.of()));
        assertTrue(evaluation.failed());
        assertTrue(evaluation.error(), evaluation.error().contains("databaseChangeLog"));
    }

    @Test
    public void anUnknownDialectIsRefusedBeforeLiquibaseRuns() {
        Evaluation evaluation = ChangelogEvaluator.evaluate(new ChangelogEvaluator.Request(CLEAN, "x.xml", List.of(), "db2",
                "DEV", false, twoChecks(Severity.BLOCKER, List.of())));
        assertTrue(evaluation.failed());
        assertTrue(evaluation.error().contains("db2"));
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }
}

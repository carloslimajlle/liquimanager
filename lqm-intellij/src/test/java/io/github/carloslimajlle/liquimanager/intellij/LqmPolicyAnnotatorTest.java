package io.github.carloslimajlle.liquimanager.intellij;

import java.util.List;

import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;

/** The annotator inside a running (headless) IntelliJ: from the editor text to the underlined changeset. */
public class LqmPolicyAnnotatorTest extends BasePlatformTestCase {

    /** The header real projects use. IntelliJ flags its namespace as an unregistered URI, as it does in a real project. */
    private static final String HEADER = """
            <?xml version="1.0" encoding="UTF-8"?>
            <databaseChangeLog xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
                               xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                               xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog
                                   http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-latest.xsd">
            """;

    private static final String CHANGELOG = HEADER + """
                <changeSet id="SUP-1-001-cria-cliente" author="ana">
                    <comment>cria cliente</comment>
                    <createTable tableName="cliente">
                        <column name="id" type="int"><constraints primaryKey="true"/></column>
                    </createTable>
                </changeSet>
                <changeSet id="SUP-1-002-limpa-cliente" author="ana">
                    <delete tableName="cliente"/>
                </changeSet>
            </databaseChangeLog>
            """;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        myFixture.enableInspections(new LqmPolicyInspection());
    }

    private List<HighlightInfo> lqm() {
        return myFixture.doHighlighting().stream()
                .filter(info -> info.getDescription() != null && info.getDescription().startsWith("LiquiManager"))
                .toList();
    }

    private HighlightInfo finding(String check) {
        return lqm().stream().filter(info -> info.getDescription().contains(check)).findFirst()
                .orElseThrow(() -> new AssertionError("no " + check + " in " + lqm().stream()
                        .map(HighlightInfo::getDescription).toList()));
    }

    /**
     * Liquibase parses XML with the JDK's parser while other parsers sit on the IDE's class path. Asserted directly, so
     * a failure says why instead of showing as "no highlight".
     */
    public void testTheEvaluationRunsInsideTheIde() {
        var file = myFixture.configureByText("003.xml", CHANGELOG);
        LqmPolicyAnnotator annotator = new LqmPolicyAnnotator();
        LqmPolicyAnnotator.Result result = annotator.doAnnotate(annotator.collectInformation(file));
        assertNotNull(result);
        assertNull(result.evaluation().error(), result.evaluation().error());
        assertEquals(2, result.evaluation().changesets());
    }

    public void testABlockingFindingIsAnErrorOnItsChangeset() {
        myFixture.configureByText("001.xml", CHANGELOG);

        HighlightInfo delete = finding("DeleteWithoutWhere");
        assertEquals(HighlightSeverity.ERROR, delete.getSeverity());
        String underlined = CHANGELOG.substring(delete.getStartOffset(), delete.getEndOffset());
        assertEquals("<changeSet id=\"SUP-1-002-limpa-cliente\" author=\"ana\">", underlined);
        assertTrue(delete.getDescription(), delete.getDescription().contains("bloqueia o deploy em DEV"));

        // IntelliJ hides the warnings an error covers; the error's tooltip names them instead.
        assertTrue(delete.getToolTip(), delete.getToolTip().contains("Também neste changeset"));
        assertTrue(delete.getToolTip(), delete.getToolTip().contains("RollbackRequired"));
        // On a changeset with no blocker, a MAJOR finding is a warning of its own.
        assertEquals(HighlightSeverity.WARNING, finding("ContextRequired").getSeverity());
    }

    public void testTheSettingsChangeTheVerdict() {
        LqmSettings.Values settings = LqmSettings.of(getProject()).getState();
        boolean before = settings.production;
        try {
            settings.production = true;
            myFixture.configureByText("002.xml", CHANGELOG.replace("<delete tableName=\"cliente\"/>",
                    "<dropTable tableName=\"legado\"/><rollback><sql>select 1</sql></rollback>"));
            assertEquals("CRITICAL blocks in production", HighlightSeverity.ERROR, finding("DropTableWarn").getSeverity());
        } finally {
            settings.production = before;
        }
    }

    /** IntelliJ already shows an error on the namespace; what Liquibase rejects must still be said, not hidden by it. */
    public void testWhatLiquibaseCannotReadIsSaid() {
        myFixture.configureByText("004.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <databaseChangeLog xmlns="http://www.liquibase.org/xml/ns/dbchangelog">
                    <changeSet id="1" author="a"><delete tableName="t"/></changeSet>
                </databaseChangeLog>
                """);
        HighlightInfo note = lqm().stream().filter(info -> info.getDescription().contains("não avaliou")).findFirst()
                .orElseThrow(() -> new AssertionError("no note in " + myFixture.doHighlighting()));
        assertEquals(HighlightSeverity.WEAK_WARNING, note.getSeverity());
    }

    public void testFilesThatAreNotChangelogsAreLeftAlone() {
        myFixture.configureByText("pom.xml", "<project><modelVersion>4.0.0</modelVersion></project>");
        assertEmpty(lqm());
    }

    public void testFormattedSqlInPlainTextIsJudged() {
        myFixture.configureByText("001.sql", """
                --liquibase formatted sql

                --changeset ana:SUP-1-002
                delete from cliente;
                --rollback select 1;
                """);
        assertEquals(HighlightSeverity.ERROR, finding("DeleteWithoutWhere").getSeverity());
    }
}

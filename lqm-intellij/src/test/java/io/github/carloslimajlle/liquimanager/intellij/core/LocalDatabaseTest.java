package io.github.carloslimajlle.liquimanager.intellij.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.util.List;
import java.util.Optional;

import org.junit.Assume;
import org.junit.Test;

public class LocalDatabaseTest {

    /** The PostgreSQL of deploy/docker-compose.yml; the test makes and drops a database of its own there. */
    private static final String ADMIN = "jdbc:postgresql://localhost:5432/lqm";
    private static final String URL = "jdbc:postgresql://localhost:5432/lqm_plugin_it";
    private static final String USER = "lqm";
    private static final String PASSWORD = "lqm";

    @Test
    public void readsTheHostOfEachEngine() {
        assertEquals("localhost", LocalDatabase.host("jdbc:postgresql://localhost:5433/clientes"));
        assertEquals("127.0.0.1", LocalDatabase.host("jdbc:sqlserver://127.0.0.1:1433;databaseName=Core;encrypt=false"));
        assertEquals("localhost", LocalDatabase.host("jdbc:sqlserver://localhost\\SQLEXPRESS;databaseName=Core"));
        assertEquals("db.empresa.com", LocalDatabase.host("jdbc:mysql://db.empresa.com:3306/app"));
        assertEquals("ora01", LocalDatabase.host("jdbc:oracle:thin:@ora01:1521/ORCL"));
        assertEquals("ora01", LocalDatabase.host("jdbc:oracle:thin:@//ora01:1521/ORCL"));
        assertEquals("[::1]", LocalDatabase.host("jdbc:postgresql://[::1]:5432/x"));
        assertNull(LocalDatabase.host("not a url"));
    }

    @Test
    public void onlyADatabaseOnThisMachineThatNoEnvironmentUses() {
        assertTrue(LocalDatabase.refusal("jdbc:postgresql://localhost:5433/clientes", List.of()).isEmpty());
        assertTrue(LocalDatabase.refusal("jdbc:sqlserver://127.0.0.1:1433;databaseName=Core", List.of()).isEmpty());

        Optional<String> remote = LocalDatabase.refusal("jdbc:sqlserver://sql-dev.empresa.com:1433;databaseName=Core_D30", List.of());
        assertTrue(remote.orElseThrow(), remote.get().contains("não é este computador"));

        Optional<String> known = LocalDatabase.refusal("jdbc:postgresql://127.0.0.1:5433/clientes/",
                List.of("jdbc:postgresql://localhost:5433/clientes"));
        assertTrue(known.orElseThrow(), known.get().contains("cadastrado no LiquiManager"));

        assertTrue(LocalDatabase.refusal(" ", List.of()).isPresent());
    }

    /** Against the PostgreSQL of deploy/docker-compose.yml, in a database of its own. Skipped when it is not running. */
    @Test
    public void updateStatusSqlAndRollbackOnARealDatabase() throws Exception {
        try (Connection c = DriverManager.getConnection(ADMIN, USER, PASSWORD)) {
            c.createStatement().execute("drop database if exists lqm_plugin_it with (force)");
            c.createStatement().execute("create database lqm_plugin_it");
        } catch (java.sql.SQLException e) {
            Assume.assumeTrue("PostgreSQL do compose (5432) fora do ar: " + e.getMessage(), false);
        }
        Path root = Files.createTempDirectory("lqm-local");
        Files.createDirectories(root.resolve("db"));
        Files.writeString(root.resolve("db/master.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <databaseChangeLog xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
                    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                    xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-latest.xsd">
                  <changeSet id="T-1-001" author="ana">
                    <createTable tableName="item"><column name="id" type="int"/></createTable>
                  </changeSet>
                  <changeSet id="T-1-002" author="ana">
                    <addColumn tableName="item"><column name="nome" type="varchar(50)"/></addColumn>
                  </changeSet>
                </databaseChangeLog>
                """);
        LocalDatabase.Target target = new LocalDatabase.Target(URL, USER, PASSWORD,
                "db/master.xml", List.of(root), "");

        LocalDatabase.Outcome sql = LocalDatabase.run(LocalDatabase.Command.UPDATE_SQL, target);
        assertTrue(sql.output(), sql.ok());
        assertTrue(sql.output(), sql.output().toUpperCase().contains("CREATE TABLE"));
        assertFalse("update-sql não pode criar nada", tableExists("item"));

        LocalDatabase.Outcome status = LocalDatabase.run(LocalDatabase.Command.STATUS, target);
        assertTrue(status.output(), status.ok() && status.output().contains("2"));

        LocalDatabase.Outcome update = LocalDatabase.run(LocalDatabase.Command.UPDATE, target);
        assertTrue(update.output(), update.ok());
        assertTrue(tableExists("item") && columnExists("nome"));

        LocalDatabase.Outcome rollback = LocalDatabase.run(LocalDatabase.Command.ROLLBACK_ONE, target);
        assertTrue(rollback.output(), rollback.ok());
        assertTrue(tableExists("item"));
        assertFalse("o rollback desfaz só o último changeset", columnExists("nome"));

        LocalDatabase.Outcome broken = LocalDatabase.run(LocalDatabase.Command.UPDATE,
                new LocalDatabase.Target(target.url(), USER, "senha-errada", "db/master.xml", List.of(root), ""));
        assertFalse(broken.ok());
        assertTrue(broken.output(), broken.output().contains("Falhou"));
    }

    private static boolean tableExists(String table) throws Exception {
        return exists("select 1 from information_schema.tables where table_name = '" + table + "'");
    }

    private static boolean columnExists(String column) throws Exception {
        return exists("select 1 from information_schema.columns where table_name = 'item' and column_name = '" + column + "'");
    }

    private static boolean exists(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             ResultSet rs = c.createStatement().executeQuery(sql)) {
            return rs.next();
        }
    }
}

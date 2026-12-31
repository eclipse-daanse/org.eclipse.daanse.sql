/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *   Stefan Bischof (bipolis.org) - initial
 */
package org.eclipse.daanse.sql.dialect.db.duckdb;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.daanse.sql.dialect.api.generator.MergeGenerator;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs the statements the DuckDB dialect generates — upsert, set-based upsert,
 * {@code read_csv} relation, {@code ATTACH} — against an in-process DuckDB.
 */
class DuckDbGeneratorsRoundTripTest {

    private static final SchemaReference MAIN = new SchemaReference(Optional.empty(), "main");
    private static final TableReference CUSTOMER = new TableReference(Optional.of(MAIN), "CUSTOMER",
            TableReference.TYPE_TABLE);

    private final DuckDbDialect dialect = new DuckDbDialect();

    @TempDir
    Path dir;

    private Connection conn;

    @BeforeEach
    void open() throws SQLException {
        conn = DriverManager.getConnection("jdbc:duckdb:" + dir.resolve("target.duckdb"));
        execute("CREATE TABLE \"CUSTOMER\" (\"ID\" BIGINT PRIMARY KEY, \"NAME\" VARCHAR(100))");
    }

    @AfterEach
    void close() throws SQLException {
        conn.close();
    }

    @Test
    void upsert_insertOrIgnore_and_insertOrUpdate() throws SQLException {
        MergeGenerator merge = dialect.mergeGenerator();
        assertThat(merge.supportsMerge()).isTrue();
        var ignore = new MergeGenerator.UpsertSpec(CUSTOMER, List.of("ID"), List.of("ID", "NAME"), List.of());
        var update = new MergeGenerator.UpsertSpec(CUSTOMER, List.of("ID"), List.of("ID", "NAME"), List.of("NAME"));

        String first = merge.upsert(ignore, List.of("1", "'first'")).orElseThrow();
        assertThat(first).isEqualTo(
                "INSERT INTO \"main\".\"CUSTOMER\" (\"ID\", \"NAME\") VALUES (1, 'first') ON CONFLICT (\"ID\") DO NOTHING");
        execute(first);
        execute(merge.upsert(ignore, List.of("1", "'ignored'")).orElseThrow());
        assertThat(name(1)).isEqualTo("first");

        execute(merge.upsert(update, List.of("1", "'second'")).orElseThrow());
        assertThat(name(1)).isEqualTo("second");
    }

    @Test
    void upsertSelect_fromCsvRelation_insertsOnlyMissingRows() throws SQLException, IOException {
        Path csv = dir.resolve("customers.csv");
        Files.writeString(csv, "ID,NAME\n1,Ada\n2,\"Grace, H.\"\n");
        String relation = dialect.bulkLoadGenerator()
                .delimitedFileRelation(csv, List.of("ID", "NAME"), ',', '"', 1).orElseThrow();
        var ignore = new MergeGenerator.UpsertSpec(CUSTOMER, List.of("ID"), List.of("ID", "NAME"), List.of());
        String sql = dialect.mergeGenerator().upsertSelect(ignore, "SELECT f.ID, f.NAME FROM " + relation + " f")
                .orElseThrow();

        execute("INSERT INTO \"CUSTOMER\" VALUES (1, 'existing')");
        execute(sql);
        execute(sql);

        assertThat(count()).isEqualTo(2);
        assertThat(name(1)).isEqualTo("existing");
        assertThat(name(2)).isEqualTo("Grace, H.");
    }

    @Test
    void attach_readsAnotherDatabase_inOneStatement() throws SQLException {
        Path source = dir.resolve("source.duckdb");
        try (Connection src = DriverManager.getConnection("jdbc:duckdb:" + source);
                Statement st = src.createStatement()) {
            st.execute("CREATE TABLE \"PERSON\" (\"ID\" BIGINT, \"NAME\" VARCHAR)");
            st.execute("INSERT INTO \"PERSON\" VALUES (7, 'Linus'), (8, 'Barbara')");
        }
        var attach = dialect.attachGenerator();
        assertThat(attach.supportsAttach()).isTrue();

        execute(attach.attach("db1", source.toString(), true).orElseThrow());
        execute("INSERT INTO \"CUSTOMER\" SELECT \"ID\", \"NAME\" FROM \"db1\".\"main\".\"PERSON\"");
        execute(attach.detach("db1").orElseThrow());

        assertThat(count()).isEqualTo(2);
        assertThat(name(8)).isEqualTo("Barbara");
    }

    @Test
    void attach_withSchemaResolution_runsAStatementWrittenForOneDatabase() throws SQLException {
        Path source = dir.resolve("db1.duckdb");
        try (Connection src = DriverManager.getConnection("jdbc:duckdb:" + source);
                Statement st = src.createStatement()) {
            st.execute("CREATE SCHEMA \"SALES\"");
            st.execute("CREATE TABLE \"SALES\".\"PERSON\" (\"ID\" BIGINT, \"NAME\" VARCHAR)");
            st.execute("INSERT INTO \"SALES\".\"PERSON\" VALUES (7, 'Linus')");
        }
        execute("CREATE SCHEMA \"DWH\"");
        execute("CREATE TABLE \"DWH\".\"PERSON_COPY\" (\"ID\" BIGINT, \"NAME\" VARCHAR)");
        var attach = dialect.attachGenerator();
        String target = attach.catalogName(dir.resolve("target.duckdb").toString()).orElseThrow();
        assertThat(target).isEqualTo("target");
        assertThat(attach.catalogName(source.toString())).contains("db1");

        execute(attach.attach("db1", source.toString(), true).orElseThrow());
        for (String sql : attach.resolveSchemas(Map.of(target, List.of("main", "DWH"), "db1",
                List.of("SALES")))) {
            execute(sql);
        }
        execute("INSERT INTO \"DWH\".\"PERSON_COPY\" SELECT \"ID\", \"NAME\" FROM \"SALES\".\"PERSON\"");
        for (String sql : attach.restoreSchemas()) {
            execute(sql);
        }
        execute(attach.detach("db1").orElseThrow());

        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT \"NAME\" FROM \"DWH\".\"PERSON_COPY\"")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).isEqualTo("Linus");
        }
    }

    private void execute(String sql) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private long count() throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT count(*) FROM \"CUSTOMER\"")) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private String name(long id) throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT \"NAME\" FROM \"CUSTOMER\" WHERE \"ID\" = " + id)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }
}

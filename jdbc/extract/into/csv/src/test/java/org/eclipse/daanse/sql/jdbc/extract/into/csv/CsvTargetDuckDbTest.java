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
*   SmartCity Jena - initial
*   Stefan Bischof (bipolis.org) - initial
*/
package org.eclipse.daanse.sql.jdbc.extract.into.csv;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.db.duckdb.DuckDbDialect;
import org.eclipse.daanse.sql.jdbc.consistent.TestDataSources;
import org.eclipse.daanse.sql.jdbc.extract.common.Extract;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractResult;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Every character of the file and the text of every kind of value can be set; the files read back in DuckDB. */
class CsvTargetDuckDbTest {

    @TempDir
    Path dir;

    private DataSource ds;
    private DuckDbDialect dialect;

    @BeforeEach
    void table() throws Exception {
        ds = TestDataSources.url("jdbc:duckdb:" + dir.resolve("db.duckdb"), null, null);
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE sales (id BIGINT, amount DECIMAL(12,2), day DATE, paid BOOLEAN, "
                    + "note VARCHAR, seen TIMESTAMP)");
            s.execute("INSERT INTO sales VALUES (1, 1234.50, DATE '2026-11-28', true, 'plain', "
                    + "TIMESTAMP '2026-11-28 10:15:30'), (2, -7.25, NULL, false, 'with ; and \"quote\"', NULL), "
                    + "(3, NULL, DATE '2026-01-02', NULL, NULL, TIMESTAMP '2026-01-02 00:00:00')");
            dialect = new DuckDbDialect(DialectInitData.fromConnection(c));
        }
    }

    private List<String> lines(Path file) throws IOException {
        return List.of(Files.readString(file, StandardCharsets.UTF_8).split("\r\n", -1));
    }

    @Test
    void everyCharacterAndEveryValueTextIsSet() throws Exception {
        ExtractResult result = Extract.from(ds, dialect).table(new TableReference("sales"))
                .profile(p -> p.connections(1))
                .into(CsvTarget.at(dir.resolve("out"))
                        .format(f -> f.fieldSeparator(';').lineDelimiter(CsvFormat.LineDelimiter.CRLF).nullText("NULL"))
                        .values(v -> v.date("dd.MM.yyyy").timestamp("dd.MM.yyyy HH:mm").decimalSeparator(',')
                                .groupSeparator('.').trueText("ja").falseText("nein"))
                        .column("id", (column, value) -> "S-" + value))
                .run();

        assertThat(result.succeeded()).as(result.report()).isTrue();
        List<Path> files = result.source("sales").files();
        assertThat(files).hasSize(1);
        assertThat(files.get(0).getFileName().toString()).isEqualTo("part-0000-00000.csv");
        assertThat(lines(files.get(0))).containsExactly(
                "id;amount;day;paid;note;seen",
                "S-1;1.234,50;28.11.2026;ja;plain;28.11.2026 10:15",
                "S-2;-7,25;NULL;nein;\"with ; and \"\"quote\"\"\";NULL",
                "S-3;NULL;02.01.2026;NULL;NULL;02.01.2026 00:00",
                "");
    }

    @Test
    void theDefaultFilesCompressedReadBackWithTheSameValues() throws Exception {
        ExtractResult result = Extract.from(ds, dialect).table(new TableReference("sales"))
                .profile(p -> p.connections(1))
                .into(CsvTarget.at(dir.resolve("gz")).gzip(true).format(f -> f.byteOrderMark(false)))
                .run();

        Path file = result.source("sales").files().get(0);
        assertThat(file.getFileName().toString()).endsWith(".csv.gz");
        try (Connection duck = DriverManager.getConnection("jdbc:duckdb:"); Statement q = duck.createStatement()) {
            q.execute("CREATE TABLE back AS SELECT * FROM read_csv('" + file.toString().replace("'", "''")
                    + "', header = true)");
            try (ResultSet rs = q.executeQuery("SELECT count(*), sum(amount), count(day), count(note), "
                    + "max(note), count(paid) FROM back")) {
                rs.next();
                assertThat(rs.getLong(1)).isEqualTo(3);
                assertThat(new BigDecimal(rs.getString(2))).isEqualByComparingTo("1227.25");
                assertThat(rs.getLong(3)).as("a null date is empty").isEqualTo(2);
                assertThat(rs.getLong(4)).isEqualTo(2);
                assertThat(rs.getString(5)).isEqualTo("with ; and \"quote\"");
                assertThat(rs.getLong(6)).isEqualTo(2);
            }
            List<String> types = new ArrayList<>();
            try (ResultSet rs = q.executeQuery("SELECT column_type FROM (DESCRIBE back)")) {
                while (rs.next()) {
                    types.add(rs.getString(1));
                }
            }
            assertThat(types).containsExactly("BIGINT", "DOUBLE", "DATE", "BOOLEAN", "VARCHAR", "TIMESTAMP");
        }
    }

    /** The CSV target needs neither Arrow nor DuckDB nor a model of the Common Warehouse Metamodel. */
    @Test
    void theMainSourcesKnowNoArrowNoDuckDbNoModel() throws IOException {
        Path main = Path.of(System.getProperty("basedir", "")).resolve("src/main/java");
        List<String> found = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(main)) {
            for (Path f : walk.filter(p -> p.toString().endsWith(".java")).toList()) {
                for (String line : Files.readAllLines(f)) {
                    if (line.startsWith("import org.apache.arrow.") || line.startsWith("import org.duckdb.")
                            || line.startsWith("import org.eclipse.emf.") || line.startsWith("import org.eclipse.daanse.cwm")) {
                        found.add(f.getFileName() + ": " + line);
                    }
                }
            }
        }
        assertThat(found).isEmpty();
    }
}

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
package org.eclipse.daanse.sql.jdbc.extract.into.parquet;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.api.Dialect;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead;
import org.eclipse.daanse.sql.jdbc.extract.common.ParallelExtract;
import org.eclipse.daanse.sql.jdbc.extract.common.ParallelExtract.Report;
import org.eclipse.daanse.sql.jdbc.extract.common.TableRead;
import org.eclipse.daanse.sql.model.schema.TableReference;

/**
 * One column per type of a database: a table with a row of values and a row of nulls goes through the extract into
 * Parquet, and DuckDB reads the files back. Each column is checked for the type DuckDB sees in the file and for the
 * value as DuckDB writes it as text (time zone UTC).
 */
final class TypeTable {

    /**
     * @param column      the column name as created
     * @param type        the type in the source database
     * @param literal     the value as a literal of the source database
     * @param parquetType the type DuckDB reads from the Parquet file
     * @param text        the value as DuckDB casts it to text
     */
    record Case(String column, String type, String literal, String parquetType, String text) {
    }

    static Case of(String column, String type, String literal, String parquetType, String text) {
        return new Case(column, type, literal, parquetType, text);
    }

    private TypeTable() {
    }

    /**
     * Creates {@code table} with an id and one column per case, writes the row of literals (id 1) and the row of
     * nulls (id 2), extracts it into Parquet under {@code dir} and gives every difference, empty when there is none.
     *
     * @param storedName the name of the table as the database stores it
     * @param settle     how long to wait after the rows are written, before the moment is taken
     */
    static List<String> check(DataSource ds, Dialect dialect, String table, String storedName, List<Case> cases,
            Path dir, Duration settle) throws Exception {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE " + table + " (id INTEGER, "
                    + cases.stream().map(k -> k.column() + " " + k.type()).collect(Collectors.joining(", ")) + ")");
            s.execute("INSERT INTO " + table + " VALUES (1, "
                    + cases.stream().map(Case::literal).collect(Collectors.joining(", ")) + ")");
            s.execute("INSERT INTO " + table + " (id) VALUES (2)");
            if (!c.getAutoCommit()) {
                c.commit();
            }
        }
        Thread.sleep(settle.toMillis());
        List<Report> reports;
        ParquetFiles.Settings settings = new ParquetFiles.Settings("zstd", 1_000, 1_000);
        try (ParquetFiles parquet = new ParquetFiles(dir, new ParquetFiles.Engine(1, "1GB", null), f -> {
        }); ConsistentRead read = ConsistentRead.open(ds, dialect.consistentReadGenerator(),
                ConsistentRead.Options.parallel(1))) {
            reports = ParallelExtract.run(read, dialect,
                    List.of(TableRead.of(new TableReference(storedName)).named("types")),
                    ParallelExtract.Options.parts(1), parquet.sinks(settings));
        }
        if (!reports.get(0).succeeded()) {
            throw new AssertionError("the extract failed", reports.get(0).failure());
        }
        String files = "read_parquet('" + dir.resolve("types").toAbsolutePath().toString().replace("'", "''")
                + "/*.parquet')";
        List<String> differences = new ArrayList<>();
        try (Connection duck = DriverManager.getConnection("jdbc:duckdb:"); Statement q = duck.createStatement()) {
            q.execute("SET TimeZone = 'UTC'");
            List<String> names = new ArrayList<>();
            List<String> types = new ArrayList<>();
            try (ResultSet rs = q.executeQuery("DESCRIBE SELECT * FROM " + files)) {
                while (rs.next()) {
                    names.add(rs.getString("column_name"));
                    types.add(rs.getString("column_type"));
                }
            }
            if (names.size() != cases.size() + 1) {
                return List.of("the file has the columns " + names);
            }
            String select = names.stream().map(n -> "CAST(\"" + n.replace("\"", "\"\"") + "\" AS VARCHAR)")
                    .collect(Collectors.joining(", "));
            List<String[]> rows = new ArrayList<>();
            try (ResultSet rs = q.executeQuery("SELECT " + select + " FROM " + files + " ORDER BY 1")) {
                while (rs.next()) {
                    String[] row = new String[names.size()];
                    for (int i = 0; i < row.length; i++) {
                        row[i] = rs.getString(i + 1);
                    }
                    rows.add(row);
                }
            }
            if (rows.size() != 2) {
                return List.of("the file has " + rows.size() + " rows");
            }
            for (int k = 0; k < cases.size(); k++) {
                Case want = cases.get(k);
                String type = types.get(k + 1);
                String value = rows.get(0)[k + 1];
                String nothing = rows.get(1)[k + 1];
                if (!want.parquetType().equals(type) || !want.text().equals(value) || nothing != null) {
                    differences.add(want.column() + " " + want.type() + ": got " + type + " " + quote(value)
                            + (nothing == null ? "" : ", null row " + quote(nothing)) + ", want " + want.parquetType()
                            + " " + quote(want.text()));
                }
            }
        }
        return differences;
    }

    private static String quote(String value) {
        return value == null ? "null" : "'" + Objects.toString(value) + "'";
    }
}

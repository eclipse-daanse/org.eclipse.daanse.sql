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

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.db.postgresql.PostgreSqlDialect;
import org.eclipse.daanse.sql.jdbc.consistent.TestDataSources;
import org.eclipse.daanse.sql.jdbc.extract.common.Extract;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractResult;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;

/** A table of PostgreSQL through CSV files into DuckDB: the same sums, and every column of the kind it had. */
@EnabledIfSystemProperty(named = "integration.docker", matches = "true")
class CsvRoundTripPostgreSqlTest {

    @TempDir
    Path dir;

    @Test
    void aTableComesBackWithTheSameSumsAndKinds() throws Exception {
        try (PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine")) {
            pg.start();
            DataSource ds = TestDataSources.url(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            String sums;
            PostgreSqlDialect dialect;
            try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
                s.execute("CREATE TABLE sales AS SELECT g::bigint AS id, (g % 7)::int AS store, "
                        + "((g % 10000) / 100.0)::numeric(10,2) AS amount, DATE '2026-01-01' + (g % 365) AS day, "
                        + "TIMESTAMP '2026-01-01 00:00:00' + g * INTERVAL '1 minute' AS seen, g % 2 = 0 AS even, "
                        + "CASE WHEN g % 10 = 0 THEN NULL ELSE 'item, \"' || (g % 100) || '\"' END AS note "
                        + "FROM generate_series(1, 200000) g");
                s.execute("ANALYZE");
                try (ResultSet rs = s.executeQuery("SELECT count(*), sum(id), sum(store), sum(amount), min(day), "
                        + "max(seen), count(*) FILTER (WHERE even), count(note) FROM sales")) {
                    rs.next();
                    sums = row(rs);
                }
                dialect = new PostgreSqlDialect(DialectInitData.fromConnection(c));
            }

            ExtractResult result = Extract.from(ds, dialect).table(new TableReference("sales"))
                    .profile(p -> p.connections(4).minPartBytes(1L << 20))
                    .into(CsvTarget.at(dir).fileRows(30_000))
                    .run();

            assertThat(result.succeeded()).as(result.report()).isTrue();
            assertThat(result.source("sales").files()).as("rolling files").hasSizeGreaterThan(4);
            try (Connection duck = DriverManager.getConnection("jdbc:duckdb:"); Statement q = duck.createStatement()) {
                q.execute("CREATE TABLE back AS SELECT * FROM read_csv('" + dir.resolve("sales").toString().replace("'", "''")
                        + "/*.csv', header = true)");
                // the decimals come back as doubles: their sum is rounded to the two places they had
                try (ResultSet rs = q.executeQuery("SELECT count(*), sum(id), sum(store), round(sum(amount), 2), "
                        + "min(day), max(seen), count(*) FILTER (WHERE even), count(note) FROM back")) {
                    rs.next();
                    assertThat(row(rs)).isEqualTo(sums);
                }
                List<String> types = new ArrayList<>();
                try (ResultSet rs = q.executeQuery("SELECT column_type FROM (DESCRIBE back)")) {
                    while (rs.next()) {
                        types.add(rs.getString(1));
                    }
                }
                assertThat(types).as("text carries no declared precision: decimals come back as doubles")
                        .containsExactly("BIGINT", "BIGINT", "DOUBLE", "DATE", "TIMESTAMP", "BOOLEAN", "VARCHAR");
            }
        }
    }

    /** A row as text, numbers as exact decimals and times in their java.time form, so that both drivers write it alike. */
    private static String row(ResultSet rs) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
            Object v = rs.getObject(i);
            String text = v instanceof Number n ? new BigDecimal(n.toString()).stripTrailingZeros().toPlainString()
                    : v instanceof Timestamp t ? t.toLocalDateTime().toString()
                    : v instanceof Date d ? d.toLocalDate().toString() : String.valueOf(v);
            sb.append(text).append('|');
        }
        return sb.toString();
    }
}

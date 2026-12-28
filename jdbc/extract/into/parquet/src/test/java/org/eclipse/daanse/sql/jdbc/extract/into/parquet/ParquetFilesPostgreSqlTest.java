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

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.db.postgresql.PostgreSqlDialect;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead;
import org.eclipse.daanse.sql.jdbc.consistent.TestDataSources;
import org.eclipse.daanse.sql.jdbc.extract.common.ParallelExtract;
import org.eclipse.daanse.sql.jdbc.extract.common.ParallelExtract.Report;
import org.eclipse.daanse.sql.jdbc.extract.common.ParallelExtract.Split;
import org.eclipse.daanse.sql.jdbc.extract.common.TableRead;
import org.eclipse.daanse.sql.jdbc.extract.into.common.RollingFiles;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * A PostgreSQL table read in parallel page ranges on one moment lands in rolling Parquet files; the files together
 * hold every row once, with the values and types of the table.
 */
@EnabledIfSystemProperty(named = "integration.docker", matches = "true")
class ParquetFilesPostgreSqlTest {

    @TempDir
    Path dir;

    @Test
    void aTableReadInPartsLandsInRollingParquetFiles() throws Exception {
        try (PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine")) {
            pg.start();
            DataSource ds = TestDataSources.url(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
                s.execute("CREATE TABLE sales AS SELECT g::bigint AS id, (g % 7)::int AS store, 'item ' || (g % 100) AS name, "
                        + "((g % 10000) / 100.0)::numeric(10,2) AS amount, DATE '2020-01-01' + (g % 2000) AS day, "
                        + "TIMESTAMP '2020-01-01 00:00:00' + g * INTERVAL '1 minute' AS seen, (g % 2 = 0) AS even, "
                        + "CASE WHEN g % 50 = 0 THEN NULL ELSE g / 3.0 END::float8 AS ratio FROM generate_series(1, 300000) g");
                PostgreSqlDialect dialect = new PostgreSqlDialect(DialectInitData.fromConnection(c));
                List<RollingFiles.File> files = new CopyOnWriteArrayList<>();
                ParquetFiles.Settings settings = new ParquetFiles.Settings("zstd", 20_000, 50_000);
                List<Report> reports;
                try (ConsistentRead read = ConsistentRead.open(ds, dialect.consistentReadGenerator(), ConsistentRead.Options.parallel(4));
                        ParquetFiles parquet = new ParquetFiles(dir, new ParquetFiles.Engine(4, "1GB", null), files::add)) {
                    reports = ParallelExtract.run(read, dialect,
                            List.of(TableRead.of(new TableReference("sales"))), ParallelExtract.Options.parts(4),
                            parquet.sinks(settings));
                }
                assertThat(reports.get(0).succeeded()).as(String.valueOf(reports.get(0).failure())).isTrue();
                assertThat(reports.get(0).split()).isEqualTo(Split.RANGES);
                assertThat(files).as("300 000 rows in files of at most 50 000").hasSizeGreaterThanOrEqualTo(6);
                assertThat(files.stream().mapToLong(RollingFiles.File::rows).sum()).isEqualTo(300_000);
                assertThat(files).allSatisfy(f -> assertThat(f.rows()).isLessThanOrEqualTo(50_000));

                String expected = "SELECT count(*), count(DISTINCT id), sum(store), sum(amount), min(day), max(seen), "
                        + "count(*) FILTER (WHERE even), count(ratio), round(sum(ratio)) FROM ";
                Object[] want = row(c, expected + "sales");
                try (Connection d = DriverManager.getConnection("jdbc:duckdb:")) {
                    Object[] got = row(d, expected + "read_parquet('" + dir.resolve("sales") + "/*.parquet')");
                    for (int i = 0; i < want.length; i++) {
                        assertThat(String.valueOf(got[i])).as("column %d", i).isEqualTo(String.valueOf(want[i]));
                    }
                    try (Statement ds2 = d.createStatement(); ResultSet rs = ds2.executeQuery(
                            "SELECT column_name, column_type FROM (DESCRIBE SELECT * FROM read_parquet('" + dir.resolve("sales") + "/*.parquet'))")) {
                        StringBuilder types = new StringBuilder();
                        while (rs.next()) {
                            types.append(rs.getString(1)).append(' ').append(rs.getString(2)).append("; ");
                        }
                        assertThat(types.toString()).isEqualTo("id BIGINT; store INTEGER; name VARCHAR; amount DECIMAL(10,2); "
                                + "day DATE; seen TIMESTAMP; even BOOLEAN; ratio DOUBLE; ");
                    }
                }
            }
        }
    }

    static Object[] row(Connection c, String sql) throws Exception {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            Object[] r = new Object[rs.getMetaData().getColumnCount()];
            for (int i = 0; i < r.length; i++) {
                Object v = rs.getObject(i + 1);
                r[i] = v instanceof BigDecimal b ? b.stripTrailingZeros().toPlainString()
                        : v instanceof Timestamp t ? t.toLocalDateTime()
                        : v instanceof Date dd ? dd.toLocalDate() : v instanceof Number n ? n.longValue() : v;
            }
            return r;
        }
    }
}

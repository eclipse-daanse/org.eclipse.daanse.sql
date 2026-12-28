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
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.db.postgresql.PostgreSqlDialect;
import org.eclipse.daanse.sql.jdbc.consistent.TestDataSources;
import org.eclipse.daanse.sql.jdbc.extract.common.Extract;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractPlanner.Assignment;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractResult;
import org.eclipse.daanse.sql.jdbc.extract.into.common.FileSizing;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Two tables of PostgreSQL go on one moment, planned by their sizes, into Parquet files and on into DuckDB tables
 * that hold the rows of the moment, though the source changes while the files are written.
 */
@EnabledIfSystemProperty(named = "integration.docker", matches = "true")
class ExtractPostgreSqlTest {

    @TempDir
    Path dir;

    static Object single(Connection c, String sql) throws Exception {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getObject(1);
        }
    }

    @Test
    void twoTablesOfOneMomentArriveInDuckDb() throws Exception {
        try (PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine")) {
            pg.start();
            DataSource ds = TestDataSources.url(pg.getJdbcUrl(), pg.getUsername(),
                    pg.getPassword());
            try (Connection c = ds.getConnection(); Statement w = c.createStatement()) {
                w.execute("CREATE TABLE sales AS SELECT g::bigint AS id, (g % 7)::int AS store, "
                        + "((g % 10000) / 100.0)::numeric(10,2) AS amount, 'item ' || (g % 100) AS name "
                        + "FROM generate_series(1, 300000) g");
                w.execute("CREATE TABLE stores AS SELECT g AS id, 'store ' || g AS name FROM generate_series(0, 6) g");
                w.execute("ANALYZE");
                BigDecimal sum = (BigDecimal) single(c, "SELECT sum(amount) FROM sales");
                PostgreSqlDialect dialect = new PostgreSqlDialect(DialectInitData.fromConnection(c));
                AtomicBoolean changed = new AtomicBoolean();
                // small files and parts, so that a small table gives several of each
                ExtractResult result = Extract.from(ds, dialect)
                        .table(new TableReference("sales"))
                        .table(new TableReference("stores"))
                        .profile(p -> p.connections(4).partsPerConnection(2).minPartBytes(1L << 20))
                        .into(ParquetTarget.at(dir).sizing(new FileSizing(256L << 10, 0.25)).onFile(f -> {
                            if (changed.compareAndSet(false, true)) {
                                try (Connection later = ds.getConnection(); Statement l = later.createStatement()) {
                                    l.execute("DELETE FROM sales WHERE id <= 5000");
                                    l.execute("UPDATE stores SET name = 'renamed'");
                                }
                            }
                        }))
                        .run();

                assertThat(result.succeeded()).as(result.report()).isTrue();
                Assignment sales = result.plan().assignments().get(0), stores = result.plan().assignments().get(1);
                assertThat(sales.parts()).as("the large table in parts").isBetween(2, 8);
                assertThat(stores.parts()).as("the small one whole").isEqualTo(1);
                assertThat(result.source("sales").parts()).isEqualTo(sales.parts());
                assertThat(result.source("sales").files()).as("rolling files").hasSizeGreaterThan(sales.parts());
                assertThat(changed).as("the source changed while files were written").isTrue();
                assertThat(result.report()).contains("sales", "stores", "ranges", "whole");

                try (Connection duck = DriverManager.getConnection("jdbc:duckdb:")) {
                    assertThat(DuckDbLoad.replace(duck, "sales", result.source("sales").files())).isEqualTo(300_000);
                    assertThat(DuckDbLoad.replace(duck, "stores", result.source("stores").files())).isEqualTo(7);
                    assertThat(new BigDecimal(single(duck, "SELECT sum(amount) FROM sales").toString()))
                            .isEqualByComparingTo(sum);
                    assertThat(single(duck, "SELECT count(*) FROM stores WHERE name = 'renamed'").toString()).isEqualTo("0");
                    assertThat(single(duck, "SELECT count(DISTINCT id) FROM sales").toString()).isEqualTo("300000");
                }
            }
        }
    }
}

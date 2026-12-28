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
package org.eclipse.daanse.sql.jdbc.extract.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.db.postgresql.PostgreSqlDialect;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead.Options;
import org.eclipse.daanse.sql.jdbc.consistent.TestDataSources;
import org.eclipse.daanse.sql.jdbc.extract.common.ParallelExtract.Report;
import org.eclipse.daanse.sql.jdbc.extract.common.ParallelExtract.Split;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Several sources read on one moment: a table cut by page ranges across the connections, a grouping statement whole;
 * another connection writes meanwhile, and every result shows the rows of the moment.
 */
@EnabledIfSystemProperty(named = "integration.docker", matches = "true")
class ParallelExtractPostgreSqlTest {

    static Object single(Connection c, String sql) throws Exception {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getObject(1);
        }
    }

    @Test
    void tablesAreCutByPagesAndAllShowTheMoment() throws Exception {
        try (PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine")) {
            pg.start();
            DataSource ds = TestDataSources.url(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            try (Connection writer = ds.getConnection(); Statement w = writer.createStatement()) {
                w.execute("CREATE TABLE sales AS SELECT g AS id, g % 7 AS store, (g % 100)::numeric(10,2) AS amount "
                        + "FROM generate_series(1, 200000) g");
                w.execute("CREATE TABLE stores AS SELECT g AS id, 'store ' || g AS name FROM generate_series(0, 6) g");
                w.execute("ANALYZE");
                long bigCount = (Long) single(writer, "SELECT count(*) FROM sales WHERE store <> 3 AND amount > 50");
                BigDecimal bigSum = (BigDecimal) single(writer, "SELECT sum(amount) FROM sales WHERE store <> 3 AND amount > 50");
                PostgreSqlDialect dialect = new PostgreSqlDialect(DialectInitData.fromConnection(writer));

                try (ConsistentRead read = ConsistentRead.open(ds, dialect.consistentReadGenerator(), Options.parallel(4))) {
                    w.execute("INSERT INTO sales SELECT g, g % 7, 99 FROM generate_series(200001, 260000) g");
                    w.execute("DELETE FROM sales WHERE id <= 1000");
                    w.execute("UPDATE stores SET name = 'renamed'");

                    Map<String, AtomicLong> rows = new ConcurrentHashMap<>();
                    Map<String, BigDecimal> sums = new ConcurrentHashMap<>();
                    Map<String, Integer> partsSeen = new ConcurrentHashMap<>();
                    List<Report> reports = ParallelExtract.run(read, dialect, List.of(
                            TableRead.of(new TableReference("sales")).named("big").columns("id", "amount")
                                    .filter("t.store <> 3 AND amount > 50"),
                            TableRead.of(new TableReference("stores")),
                            new StatementRead("per store", "SELECT store, sum(amount) FROM sales GROUP BY store")),
                            ParallelExtract.Options.parts(8), (query, part, columns) -> {
                                partsSeen.merge(query, 1, Integer::sum);
                                return batch -> {
                                    rows.computeIfAbsent(query, k -> new AtomicLong()).addAndGet(batch.rows());
                                    if (query.equals("big")) {
                                        BigDecimal s = BigDecimal.ZERO;
                                        for (Object[] r : batch.asRows()) {
                                            s = s.add((BigDecimal) r[1]);
                                        }
                                        sums.merge(query, s, BigDecimal::add);
                                    }
                                    if (query.equals("stores")) {
                                        for (Object[] r : batch.asRows()) {
                                            assertThat(r[1]).as("the name at the moment").isNotEqualTo("renamed");
                                        }
                                    }
                                };
                            });

                    assertThat(reports).allSatisfy(r -> assertThat(r.succeeded()).as(r.name()).isTrue());
                    assertThat(reports.get(0).split()).isEqualTo(Split.RANGES);
                    assertThat(reports.get(0).parts()).isEqualTo(8);
                    assertThat(reports.get(2).split()).as("a statement is read whole").isEqualTo(Split.WHOLE);
                    assertThat(rows.get("big").get()).as("rows of the moment").isEqualTo(bigCount);
                    assertThat(reports.get(0).rows()).isEqualTo(bigCount);
                    assertThat(sums.get("big")).isEqualByComparingTo(bigSum);
                    assertThat(rows.get("stores").get()).isEqualTo(7);
                    assertThat(rows.get("per store").get()).isEqualTo(7);
                    assertThat(partsSeen.get("big")).isEqualTo(8);
                }
            }
        }
    }

    /**
     * Only plain tables have pages to cut by: a view and the parent of a partitioned table are read whole, or by their
     * key when they name one; an empty table is one part.
     */
    @Test
    void objectsWithoutPagesOfTheirOwnAreReadWholeOrByTheirKey() throws Exception {
        try (PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine")) {
            pg.start();
            DataSource ds = TestDataSources.url(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            try (Connection writer = ds.getConnection(); Statement w = writer.createStatement()) {
                w.execute("CREATE TABLE \"Sales\" (\"Id\" bigint, \"Year\" int) PARTITION BY RANGE (\"Year\")");
                w.execute("CREATE TABLE sales_2025 PARTITION OF \"Sales\" FOR VALUES FROM (2025) TO (2026)");
                w.execute("CREATE TABLE sales_2026 PARTITION OF \"Sales\" FOR VALUES FROM (2026) TO (2027)");
                w.execute("INSERT INTO \"Sales\" SELECT g, 2025 + g % 2 FROM generate_series(1, 50000) g");
                w.execute("CREATE VIEW recent AS SELECT * FROM \"Sales\" WHERE \"Year\" = 2026");
                w.execute("CREATE TABLE nothing (id bigint)");
                w.execute("ANALYZE");
                PostgreSqlDialect dialect = new PostgreSqlDialect(DialectInitData.fromConnection(writer));
                try (ConsistentRead read = ConsistentRead.open(ds, dialect.consistentReadGenerator(), Options.parallel(4))) {
                    Map<String, AtomicLong> rows = new ConcurrentHashMap<>();
                    List<Report> reports = ParallelExtract.run(read, dialect, List.of(
                            TableRead.of(new TableReference("Sales")),
                            TableRead.of(new TableReference("Sales")).named("by key").keyColumn("Id"),
                            TableRead.of(new TableReference("recent")).keyColumn("Id"),
                            TableRead.of(new TableReference("nothing")),
                            TableRead.of(new TableReference("sales_2025"))),
                            ParallelExtract.Options.parts(4),
                            (source, part, columns) -> batch -> rows.computeIfAbsent(source, k -> new AtomicLong())
                                    .addAndGet(batch.rows()));

                    assertThat(reports).allSatisfy(r -> assertThat(r.succeeded()).as(r.name()).isTrue());
                    assertThat(reports.get(0).split()).as("partitioned parent").isEqualTo(Split.WHOLE);
                    assertThat(rows.get("Sales").get()).isEqualTo(50000);
                    assertThat(reports.get(1).split()).as("partitioned parent with a key").isEqualTo(Split.KEY);
                    assertThat(reports.get(1).parts()).isEqualTo(4);
                    assertThat(rows.get("by key").get()).isEqualTo(50000);
                    assertThat(reports.get(2).split()).as("view with a key").isEqualTo(Split.KEY);
                    assertThat(rows.get("recent").get()).isEqualTo(25000);
                    assertThat(reports.get(3).split()).as("empty table").isEqualTo(Split.WHOLE);
                    assertThat(rows).doesNotContainKey("nothing");
                    assertThat(reports.get(4).split()).as("a partition is a plain table").isEqualTo(Split.RANGES);
                    assertThat(rows.get("sales_2025").get()).isEqualTo(25000);
                }
            }
        }
    }
}

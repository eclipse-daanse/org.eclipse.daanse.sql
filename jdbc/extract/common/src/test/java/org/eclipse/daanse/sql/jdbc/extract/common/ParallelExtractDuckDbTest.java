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

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.db.duckdb.DuckDbDialect;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead.Options;
import org.eclipse.daanse.sql.jdbc.consistent.TestDataSources;
import org.eclipse.daanse.sql.jdbc.extract.common.ParallelExtract.Report;
import org.eclipse.daanse.sql.jdbc.extract.common.ParallelExtract.Split;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Without page ranges a statement is split by ranges of the key it names; the parts together give every row once,
 * the row whose key is null included.
 */
class ParallelExtractDuckDbTest {

    @TempDir
    Path dir;

    @Test
    void withoutStorageRangesATableIsCutByItsKeyAndGivesEveryRowOnce() throws Exception {
        DataSource ds = TestDataSources.url("jdbc:duckdb:" + dir.resolve("db.duckdb"), null, null);
        try (Connection writer = ds.getConnection(); Statement w = writer.createStatement()) {
            w.execute("CREATE TABLE sales AS SELECT range AS id, range % 7 AS store FROM range(1, 10001)");
            w.execute("INSERT INTO sales VALUES (NULL, 1)");
            DuckDbDialect dialect = new DuckDbDialect(DialectInitData.fromConnection(writer));
            try (ConsistentRead read = ConsistentRead.open(ds, dialect.consistentReadGenerator(), Options.parallel(4))) {
                w.execute("INSERT INTO sales SELECT range, 0 FROM range(10001, 12001)");

                Set<Object> ids = ConcurrentHashMap.newKeySet();
                long[] nulls = { 0 };
                List<Report> reports = ParallelExtract.run(read, dialect,
                        List.of(TableRead.of(new TableReference("sales")).columns("id", "store").filter("store <> 3")
                                .keyColumn("id")),
                        ParallelExtract.Options.parts(5), (query, part, columns) -> batch -> {
                            for (Object[] r : batch.asRows()) {
                                if (r[0] == null) {
                                    nulls[0]++;
                                } else {
                                    assertThat(ids.add(r[0])).as("row %s read once", r[0]).isTrue();
                                }
                            }
                        });

                Report r = reports.get(0);
                assertThat(r.succeeded()).isTrue();
                assertThat(r.split()).isEqualTo(Split.KEY);
                assertThat(r.parts()).isEqualTo(5);
                long expected = 10000 - 10000 / 7 - (10000 % 7 >= 3 ? 1 : 0);
                assertThat(ids).hasSize((int) expected);
                assertThat(nulls[0]).as("the row whose key is null").isEqualTo(1);
                assertThat(r.rows()).isEqualTo(expected + 1);
            }
        }
    }

    @Test
    void namesAreReadAsTheyAreStoredAndAStatementIsReadWholeBesideACutTable() throws Exception {
        DataSource ds = TestDataSources.url("jdbc:duckdb:" + dir.resolve("names.duckdb"), null, null);
        try (Connection writer = ds.getConnection(); Statement w = writer.createStatement()) {
            w.execute("CREATE SCHEMA \"Shop\"");
            w.execute("CREATE TABLE \"Shop\".\"Sales Of Day\" AS SELECT range AS \"Id\", range % 5 AS \"select\""
                    + " FROM range(0, 1000)");
            DuckDbDialect dialect = new DuckDbDialect(DialectInitData.fromConnection(writer));
            try (ConsistentRead read = ConsistentRead.open(ds, dialect.consistentReadGenerator(), Options.parallel(2))) {
                Map<String, Long> rows = new ConcurrentHashMap<>();
                Map<String, String> firstColumn = new ConcurrentHashMap<>();
                TableReference table = new TableReference(Optional.of(new SchemaReference("Shop")), "Sales Of Day");
                List<Report> reports = ParallelExtract.run(read, dialect,
                        List.of(TableRead.of(table).columns("select", "Id").keyColumn("Id").parts(4),
                                new StatementRead("per kind", "SELECT \"select\", count(*) FROM \"Shop\".\"Sales Of Day\""
                                        + " GROUP BY \"select\"")),
                        ParallelExtract.Options.parts(2), (source, part, columns) -> {
                            firstColumn.put(source, columns.get(0).name());
                            return batch -> rows.merge(source, (long) batch.rows(), Long::sum);
                        });

                assertThat(reports.get(0).split()).isEqualTo(Split.KEY);
                assertThat(reports.get(0).parts()).as("the parts the table names win over the options").isEqualTo(4);
                assertThat(reports.get(0).name()).isEqualTo("Sales Of Day");
                assertThat(rows.get("Sales Of Day")).isEqualTo(1000);
                assertThat(firstColumn.get("Sales Of Day")).as("the columns in the order asked for").isEqualTo("select");
                assertThat(reports.get(1).split()).isEqualTo(Split.WHOLE);
                assertThat(reports.get(1).parts()).isEqualTo(1);
                assertThat(rows.get("per kind")).isEqualTo(5);
            }
        }
    }

    /**
     * A sink that fails ends its part with an abort, never with an end; the connection stays in the read, because
     * the database did not fail, and the next source is read on it.
     */
    @Test
    void aFailingSinkIsAbortedOnceAndTheNextSourceIsStillRead() throws Exception {
        DataSource ds = TestDataSources.url("jdbc:duckdb:" + dir.resolve("abort.duckdb"), null, null);
        try (Connection writer = ds.getConnection(); Statement w = writer.createStatement()) {
            w.execute("CREATE TABLE sales AS SELECT range AS id FROM range(0, 5000)");
            w.execute("CREATE TABLE stores AS SELECT range AS id FROM range(0, 7)");
            DuckDbDialect dialect = new DuckDbDialect(DialectInitData.fromConnection(writer));
            try (ConsistentRead read = ConsistentRead.open(ds, dialect.consistentReadGenerator(), Options.parallel(1))) {
                Map<String, List<String>> calls = new ConcurrentHashMap<>();
                List<Report> reports = ParallelExtract.run(read, dialect,
                        List.of(TableRead.of(new TableReference("sales")), TableRead.of(new TableReference("stores"))),
                        ParallelExtract.Options.parts(1).withFetchSize(1_000).withBatchSize(1_000), (source, part, columns) -> new BatchSink() {
                            int batches;

                            @Override
                            public void accept(ColumnBatch rows) {
                                calls.computeIfAbsent(source, k -> new ArrayList<>()).add("batch");
                                if (source.equals("sales") && ++batches == 2) {
                                    throw new IllegalStateException("disk full");
                                }
                            }

                            @Override
                            public void end() {
                                calls.get(source).add("end");
                            }

                            @Override
                            public void abort(Throwable cause) {
                                calls.get(source).add("abort: " + cause.getMessage());
                            }
                        });

                assertThat(calls.get("sales")).containsExactly("batch", "batch", "abort: disk full");
                assertThat(reports.get(0).failure()).hasMessage("disk full");
                assertThat(calls.get("stores")).containsExactly("batch", "end");
                assertThat(reports.get(1).succeeded()).isTrue();
                assertThat(reports.get(1).rows()).isEqualTo(7);
            }
        }
    }
}

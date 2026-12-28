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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.db.duckdb.DuckDbDialect;
import org.eclipse.daanse.sql.jdbc.consistent.TestDataSources;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractProfile.Schedule;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The entry point on DuckDB: the order of the sources, the plan of each schedule, the result. */
class ExtractDuckDbTest {

    @TempDir
    Path dir;

    private DataSource ds;
    private DuckDbDialect dialect;

    /** Records which part of which source is opened, in order, and counts the rows. */
    private static final class Recording implements ExtractTarget {
        final List<String> opened = new CopyOnWriteArrayList<>();
        final Map<String, AtomicLong> rows = new ConcurrentHashMap<>();
        boolean prepared, completed, closed;

        @Override
        public void prepare(ExtractProfile profile, List<ExtractPlanner.Estimate> estimates) {
            prepared = true;
        }

        @Override
        public BatchSink open(String source, int part, Columns columns) {
            opened.add(source + "#" + part);
            return batch -> rows.computeIfAbsent(source, k -> new AtomicLong()).addAndGet(batch.rows());
        }

        @Override
        public void complete() {
            completed = true;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    @BeforeEach
    void tables() throws Exception {
        ds = TestDataSources.url("jdbc:duckdb:" + dir.resolve("db.duckdb"), null, null);
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE small AS SELECT range AS id FROM range(0, 100)");
            s.execute("CREATE TABLE big AS SELECT range AS id, range % 7 AS store FROM range(0, 200000)");
            s.execute("CREATE TABLE mid AS SELECT range AS id FROM range(0, 20000)");
            dialect = new DuckDbDialect(DialectInitData.fromConnection(c));
        }
    }

    private Extract extract() {
        return Extract.from(ds, dialect)
                .table(TableRead.of(new TableReference("small")).keyColumn("id"))
                .table(TableRead.of(new TableReference("big")).keyColumn("id"))
                .table(TableRead.of(new TableReference("mid")).keyColumn("id"))
                .statement("per store", "SELECT store, count(*) FROM big GROUP BY store");
    }

    @Test
    void theLargestSourceIsReadFirstAndTheResultKeepsTheGivenOrder() throws Exception {
        Recording target = new Recording();
        ExtractResult result = extract()
                .profile(p -> p.connections(1).partsPerConnection(8).minPartBytes(64 << 10)
                        .schedule(Schedule.LARGEST_FIRST))
                .into(target).run();

        assertThat(result.succeeded()).as(result.report()).isTrue();
        assertThat(target.opened.get(0)).as("the largest source first").startsWith("big#");
        assertThat(target.opened.get(target.opened.size() - 1)).as("a statement has no estimate: last")
                .startsWith("per store#");
        assertThat(result.sources()).extracting(ExtractResult.SourceResult::name)
                .containsExactly("small", "big", "mid", "per store");
        assertThat(result.source("big").rows()).isEqualTo(200_000);
        assertThat(result.source("per store").rows()).isEqualTo(7);
        assertThat(result.rows()).isEqualTo(100 + 200_000 + 20_000 + 7);
        assertThat(target.prepared && target.completed && target.closed).isTrue();
    }

    /** Shared, the parts of the one connection follow the sizes; sequential, every table gets all of them. */
    @Test
    void sequentialPlansEachSourceAlone() throws Exception {
        ExtractResult shared = extract()
                .profile(p -> p.connections(1).partsPerConnection(8).minPartBytes(64 << 10).schedule(Schedule.SHARED))
                .into(new Recording()).run();
        ExtractResult sequential = extract()
                .profile(p -> p.connections(1).partsPerConnection(8).minPartBytes(64 << 10)
                        .schedule(Schedule.SEQUENTIAL))
                .into(new Recording()).run();

        assertThat(shared.source("mid").parts()).as("a tenth of the bytes, a tenth of the parts").isEqualTo(1);
        assertThat(sequential.source("mid").parts()).as("alone, all eight parts").isEqualTo(8);
        assertThat(sequential.source("big").parts()).isEqualTo(8);
        assertThat(sequential.source("small").parts()).as("smaller than one part").isEqualTo(1);
        assertThat(sequential.rows()).isEqualTo(shared.rows());
    }

    @Test
    void twoSourcesOfOneNameAndNoTargetAreRefused() {
        assertThatThrownBy(() -> Extract.from(ds, dialect).table(new TableReference("big"))
                .table(TableRead.of(new TableReference("mid")).named("big")).into(new Recording()).run())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("big");
        assertThatThrownBy(() -> Extract.from(ds, dialect).table(new TableReference("big")).run())
                .isInstanceOf(IllegalStateException.class);
    }
}

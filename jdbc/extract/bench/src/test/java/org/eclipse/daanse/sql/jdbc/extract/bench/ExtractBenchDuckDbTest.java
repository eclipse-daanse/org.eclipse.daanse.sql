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
package org.eclipse.daanse.sql.jdbc.extract.bench;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.eclipse.daanse.sql.jdbc.extract.bench.ExtractBench.Mode;
import org.eclipse.daanse.sql.jdbc.extract.bench.ExtractBench.Result;
import org.eclipse.daanse.sql.jdbc.extract.bench.ExtractBench.Settings;
import org.eclipse.daanse.sql.jdbc.extract.bench.ExtractBench.Sink;
import org.eclipse.daanse.sql.jdbc.extract.bench.ExtractBench.Table;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractProfile;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractProfile.Schedule;
import org.eclipse.daanse.sql.jdbc.extract.common.StatementRead;
import org.eclipse.daanse.sql.jdbc.extract.common.TableRead;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A large and three small tables of a DuckDB file run through every stage; the bench writes its three files, every
 * variant reads all rows, and the profile it writes loads again.
 */
class ExtractBenchDuckDbTest {

    @TempDir
    Path dir;

    @Test
    void everyStageRunsAndTheBestBecomesAProfile() throws Exception {
        BenchMain.UrlDataSource ds = new BenchMain.UrlDataSource("jdbc:duckdb:" + dir.resolve("shop.duckdb"), null, null);
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE sales AS SELECT range AS id, range % 7 AS store, (range % 100) * 1.5 AS amount FROM range(200000)");
            for (int i = 1; i <= 3; i++) {
                s.execute("CREATE TABLE small" + i + " AS SELECT range AS id, 'name ' || range AS name FROM range(1000)");
            }
        }
        List<Table> tables = List.of(Table.parse("sales:id"), Table.parse("small1:id"), Table.parse("small2:id"),
                Table.parse("per_store=SELECT store, sum(amount) FROM sales GROUP BY store"));
        Settings settings = new Settings(List.of(1, 2), List.of(1, 2), List.of(1_000, 10_000), List.of(false, true),
                List.of(Schedule.values()), 1, Mode.STAGED, Sink.COUNT, Duration.ofMinutes(5), 0);
        Path out = dir.resolve("bench");
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        Result best;
        try (Connection c = ds.getConnection()) {
            best = new ExtractBench(ds, BenchMain.dialectOf(c), tables, settings, out,
                    new PrintStream(log, true, StandardCharsets.UTF_8)).run();
        }

        assertThat(best.ok()).as(log.toString(StandardCharsets.UTF_8)).isTrue();
        assertThat(best.rows()).isEqualTo(200_000 + 1_000 + 1_000 + 7);
        assertThat(out.resolve("results.csv")).exists();
        assertThat(Files.readString(out.resolve("summary.md"))).contains("## schedule", "## Best", "DuckDbDialect");
        String csv = Files.readString(out.resolve("results.csv"));
        assertThat(csv).as("every schedule measured").contains("SEQUENTIAL", "SHARED", "INTERLEAVED", "LARGEST_FIRST");
        assertThat(csv).as("no variant lost or doubled rows").doesNotContain("rows differ");
        ExtractProfile profile = ExtractProfile.load(out.resolve("extract-profile.properties"));
        assertThat(profile.connections()).isEqualTo(best.variant().connections());
        assertThat(profile.schedule()).isEqualTo(best.variant().schedule());
        assertThat(profile.note()).contains("DuckDB", "4 tables");
    }

    @Test
    void tablesAreWrittenAsTableWithKeyOrAsStatement() {
        TableRead sales = TableRead.of(new TableReference(Optional.of(new SchemaReference("shop")), "sales"))
                .named("shop.sales");
        assertThat(Table.parse("shop.sales")).isEqualTo(new Table(sales));
        assertThat(Table.parse(" shop.sales:id ")).isEqualTo(new Table(sales.keyColumn("id")));
        assertThat(Table.parse("Sales").source()).isEqualTo(TableRead.of(new TableReference("Sales")));
        assertThat(Table.parse("big=SELECT * FROM t WHERE x = 1"))
                .isEqualTo(new Table(new StatementRead("big", "SELECT * FROM t WHERE x = 1")));
    }
}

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

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.eclipse.daanse.sql.jdbc.extract.bench.ExtractBench.Mode;
import org.eclipse.daanse.sql.jdbc.extract.bench.ExtractBench.Result;
import org.eclipse.daanse.sql.jdbc.extract.bench.ExtractBench.Settings;
import org.eclipse.daanse.sql.jdbc.extract.bench.ExtractBench.Sink;
import org.eclipse.daanse.sql.jdbc.extract.bench.ExtractBench.Table;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractProfile;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractProfile.Schedule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.oracle.OracleContainer;

/**
 * The bench against a database in a container, filled with tables of given sizes. In a normal test run it reads two
 * small tables with few variants; with system properties it is the harness of a real measurement:
 * <ul>
 * <li>{@code bench.db}: {@code postgres} (default) or {@code oracle};</li>
 * <li>{@code bench.tables}: {@code name:rows,...} (default {@code small:20000,large:200000});</li>
 * <li>{@code bench.connections}: the connections to try (default {@code 2,4});</li>
 * <li>{@code bench.cpus}: the cores the database container may use (default: no limit);</li>
 * <li>{@code bench.out}: where the summary and the profile go (default: a temporary folder).</li>
 * </ul>
 */
@EnabledIfSystemProperty(named = "integration.docker", matches = "true")
class ExtractBenchContainerTest {

    @TempDir
    Path dir;

    @Test
    void theBenchFindsAProfileForTablesOfGivenSizes() throws Exception {
        String db = System.getProperty("bench.db", "postgres");
        List<String[]> tables = new ArrayList<>();
        for (String t : System.getProperty("bench.tables", "small:20000,large:200000").split(",")) {
            tables.add(t.trim().split(":"));
        }
        long cpus = Long.parseLong(System.getProperty("bench.cpus", "0"));
        Path out = Path.of(System.getProperty("bench.out", dir.resolve("bench").toString()));
        try (JdbcDatabaseContainer<?> container = db.equals("oracle")
                ? new OracleContainer("gvenzl/oracle-free:23-slim-faststart").withStartupTimeout(Duration.ofMinutes(5))
                : new PostgreSQLContainer<>("postgres:16-alpine").withCommand("postgres", "-c", "max_connections=200")) {
            if (cpus > 0) {
                container.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withNanoCPUs(cpus * 1_000_000_000L));
            }
            container.start();
            BenchMain.UrlDataSource ds = new BenchMain.UrlDataSource(container.getJdbcUrl(), container.getUsername(),
                    container.getPassword());
            List<Table> list = new ArrayList<>();
            try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
                for (String[] t : tables) {
                    fill(s, db, t[0], Long.parseLong(t[1]));
                    // names as the database stores them: Oracle keeps unquoted names in upper case
                    list.add(Table.parse(db.equals("oracle") ? t[0].toUpperCase(Locale.ROOT) : t[0]));
                }
            }
            if (db.equals("oracle")) {
                // a moment taken right after the tables were made can fall before them (ORA-01466)
                Thread.sleep(5_000);
            }
            List<Integer> connections = new ArrayList<>();
            for (String n : System.getProperty("bench.connections", "2,4").split(",")) {
                connections.add(Integer.parseInt(n.trim()));
            }
            Settings settings = new Settings(connections, List.of(2), List.of(10_000), List.of(false),
                    List.of(Schedule.values()), 1, Mode.STAGED, Sink.COUNT, Duration.ofHours(4), (int) cpus);
            Result best;
            try (Connection c = ds.getConnection()) {
                best = new ExtractBench(ds, BenchMain.dialectOf(c), list, settings, out, System.out).run();
            }

            assertThat(best.ok()).isTrue();
            long rows = tables.stream().mapToLong(t -> Long.parseLong(t[1])).sum();
            assertThat(best.rows()).isEqualTo(rows);
            assertThat(out.resolve("summary.md")).exists();
            ExtractProfile profile = ExtractProfile.load(out.resolve("extract-profile.properties"));
            assertThat(profile.connections()).as("the profile holds the best variant").isEqualTo(best.variant().connections());
            System.out.println(Files.readString(out.resolve("summary.md")));
        }
    }

    /** A table of eight columns of the usual kinds, with {@code rows} rows. */
    private static void fill(Statement s, String db, String name, long rows) throws Exception {
        if (db.equals("oracle")) {
            s.execute("CREATE TABLE " + name + " (id NUMBER(19), k1 NUMBER(10), k2 NUMBER(10), name VARCHAR2(40), "
                    + "day DATE, amount NUMBER(18,4), qty NUMBER(10), price BINARY_DOUBLE)");
            long outer = (rows + 9_999) / 10_000;
            s.execute("INSERT /*+ APPEND */ INTO " + name + " SELECT g, MOD(g, 5000), MOD(g, 200), 'item number ' "
                    + "|| MOD(g, 1000), DATE '2020-01-01' + MOD(g, 2000), MOD(g, 100000000) / 10000, 1 + MOD(g, 50), "
                    + "MOD(g, 100000) / 100 FROM (SELECT (a.n - 1) * 10000 + b.n AS g FROM (SELECT LEVEL n FROM dual "
                    + "CONNECT BY LEVEL <= " + outer + ") a, (SELECT LEVEL n FROM dual CONNECT BY LEVEL <= 10000) b) "
                    + "WHERE g <= " + rows);
            s.execute("COMMIT");
            s.execute("BEGIN DBMS_STATS.GATHER_TABLE_STATS(USER, '" + name.toUpperCase(Locale.ROOT) + "'); END;");
        } else {
            s.execute("CREATE UNLOGGED TABLE " + name + " AS SELECT g::bigint AS id, (g % 5000)::int AS k1, "
                    + "(g % 200)::int AS k2, 'item number ' || (g % 1000) AS name, DATE '2020-01-01' + (g % 2000)::int "
                    + "AS day, ((g % 100000000) / 10000.0)::numeric(18,4) AS amount, (1 + g % 50)::int AS qty, "
                    + "((g % 100000) / 100.0)::float8 AS price FROM generate_series(1, " + rows + ") g");
            s.execute("VACUUM ANALYZE " + name);
        }
    }
}

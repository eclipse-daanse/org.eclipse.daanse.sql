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
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.db.oracle.OracleDialect;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead.Options;
import org.eclipse.daanse.sql.jdbc.consistent.TestDataSources;
import org.eclipse.daanse.sql.jdbc.extract.common.ParallelExtract.Report;
import org.eclipse.daanse.sql.jdbc.extract.common.ParallelExtract.Split;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * Oracle: every connection reads as of one system change number, a table is cut into ROWID ranges, and what a
 * writer changes after the moment stays unseen. The ranges come from a block sample for a reader without rights on
 * the catalog and from the extents for one with them.
 */
@EnabledIfSystemProperty(named = "integration.docker", matches = "true")
class ParallelExtractOracleTest {

    static Object single(Connection c, String sql) throws Exception {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getObject(1);
        }
    }

    /**
     * The Oracle images to read on, comma separated in {@code -Doracle.images}; 23 by default. Measured on 23 (Free),
     * 21, 18 and 11 (XE); the test checks that the database is the version its image names.
     */
    private static List<String> images() {
        return Arrays.stream(System.getProperty("oracle.images", "gvenzl/oracle-free:23-slim-faststart").split(","))
                .map(String::trim).filter(i -> !i.isEmpty()).toList();
    }

    /**
     * Users with plain rights only: the owner reads its own tables in ROWID ranges, in parallel, as of one change
     * number; a reader with SELECT alone reads them on one connection in a read-only transaction, until the owner
     * grants FLASHBACK; a statement among the sources sends the read to one connection as well. Every read gives the
     * rows of its moment while a writer changes them, and nothing needs a grant of SYS.
     */
    @Test
    void tablesAreReadOnTheMomentWithPlainRights() throws Exception {
        for (String image : images()) {
            readOnTheMoment(image);
        }
    }

    private static void readOnTheMoment(String image) throws Exception {
        // the service of the pluggable database, or of the whole database before 12
        String service = image.contains("oracle-free") ? "FREEPDB1" : image.contains(":11") ? "XE" : "XEPDB1";
        try (GenericContainer<?> ora = new GenericContainer<>(DockerImageName.parse(image))
                .withEnv("ORACLE_PASSWORD", "admin").withEnv("APP_USER", "owner").withEnv("APP_USER_PASSWORD", "owner")
                .withExposedPorts(1521).waitingFor(Wait.forLogMessage(".*DATABASE IS READY TO USE.*\\s", 1)
                        .withStartupTimeout(Duration.ofMinutes(10)))) {
            ora.start();
            String url = "jdbc:oracle:thin:@" + ora.getHost() + ":" + ora.getMappedPort(1521) + "/" + service;
            Properties sys = new Properties();
            sys.put("user", "sys");
            sys.put("password", "admin");
            sys.put("internal_logon", "sysdba");
            try (Connection admin = DriverManager.getConnection(url, sys); Statement a = admin.createStatement()) {
                // a user that may log on and nothing more; what it reads, the owner grants
                a.execute("CREATE USER reader IDENTIFIED BY reader");
                a.execute("GRANT CREATE SESSION TO reader");
            }
            DataSource owner = TestDataSources.url(url, "owner", "owner");
            DataSource reader = TestDataSources.url(url, "reader", "reader");
            try (Connection writer = owner.getConnection(); Statement w = writer.createStatement()) {
                w.execute("CREATE TABLE sales AS SELECT level AS id, MOD(level, 7) AS store, "
                        + "CAST(MOD(level, 100) AS NUMBER(10,2)) AS amount FROM dual CONNECT BY level <= 200000");
                w.execute("CREATE TABLE stores AS SELECT level - 1 AS id, 'store ' || (level - 1) AS name FROM dual "
                        + "CONNECT BY level <= 7");
                w.execute("BEGIN DBMS_STATS.GATHER_TABLE_STATS(USER, 'SALES'); END;");
                w.execute("GRANT SELECT ON sales TO reader");
                w.execute("GRANT SELECT ON stores TO reader");
                int version = Integer.parseInt(image.replaceAll(".*:(\\d+).*", "$1"));
                assertThat(writer.getMetaData().getDatabaseMajorVersion()).as("the database of %s", image)
                        .isEqualTo(version);
                OracleDialect dialect = new OracleDialect(DialectInitData.fromConnection(writer));
                List<Source> own = tables(Optional.empty());
                List<Source> others = tables(Optional.of(new SchemaReference("OWNER")));

                assertThat(extract(owner, dialect, writer, 1, own)).as("%s: the owner's own tables", image).isEmpty();
                // 23 names the missing grant (ORA-41900), before 23 it is ORA-01031: insufficient privileges
                assertThat(extract(reader, dialect, writer, 2, others)).as("%s: SELECT alone", image)
                        .hasValueSatisfying(why -> assertThat(why).startsWith("sales: ").containsAnyOf("ORA-41900",
                                "ORA-01031"));
                w.execute("GRANT FLASHBACK ON sales TO reader");
                w.execute("GRANT FLASHBACK ON stores TO reader");
                assertThat(extract(reader, dialect, writer, 3, others)).as("%s: the owner granted FLASHBACK", image)
                        .isEmpty();
                List<Source> withStatement = new ArrayList<>(own);
                withStatement.add(new StatementRead("per store", "SELECT store, SUM(amount) FROM sales GROUP BY store"));
                assertThat(extract(owner, dialect, writer, 4, withStatement)).as("%s: a statement", image)
                        .hasValueSatisfying(why -> assertThat(why).contains("per store is a statement"));
            }
        }
    }

    private static List<Source> tables(Optional<SchemaReference> owner) {
        return List.of(TableRead.of(new TableReference(owner, "SALES")).named("sales").columns("ID", "AMOUNT"),
                TableRead.of(new TableReference(owner, "STORES")).named("stores").columns("ID", "NAME"));
    }

    /**
     * One read that opens its moment, then lets the writer insert, delete and rename; gives why it changed to one
     * connection.
     */
    private static Optional<String> extract(DataSource ds, OracleDialect dialect, Connection writer, int round,
            List<Source> sources) throws Exception {
        // Oracle keeps the change number of a time in steps of seconds: the moment may lie before the last write
        Thread.sleep(5_000);
        long count = ((BigDecimal) single(writer, "SELECT COUNT(*) FROM sales")).longValue();
        BigDecimal sum = (BigDecimal) single(writer, "SELECT SUM(amount) FROM sales");
        try (Statement w = writer.createStatement();
                ConsistentRead read = ConsistentRead.open(ds, dialect.consistentReadGenerator(), Options.parallel(4))) {
            assertThat(read.consistent()).isTrue();
            assertThat(read.momentInStatements()).isTrue();
            assertThat(read.connections()).isEqualTo(4);
            w.execute("INSERT INTO sales SELECT " + round + " * 1000000 + level, MOD(level, 7), 99 FROM dual "
                    + "CONNECT BY level <= 60000");
            w.execute("DELETE FROM sales WHERE id <= " + round * 1000);
            w.execute("UPDATE stores SET name = 'renamed " + round + "'");

            Optional<String> oneConnection = ParallelExtract.placeOnTheMoment(read, dialect, sources);
            Map<String, AtomicLong> rows = new ConcurrentHashMap<>();
            Map<String, BigDecimal> sums = new ConcurrentHashMap<>();
            List<Report> reports = ParallelExtract.run(read, dialect, sources, ParallelExtract.Options.parts(8),
                    (query, part, columns) -> batch -> {
                        rows.computeIfAbsent(query, k -> new AtomicLong()).addAndGet(batch.rows());
                        if (query.equals("sales")) {
                            BigDecimal s = BigDecimal.ZERO;
                            for (Object[] r : batch.asRows()) {
                                s = s.add((BigDecimal) r[1]);
                            }
                            sums.merge(query, s, BigDecimal::add);
                        }
                        if (query.equals("stores")) {
                            for (Object[] r : batch.asRows()) {
                                assertThat(r[1]).as("the name at the moment").isNotEqualTo("renamed " + round);
                            }
                        }
                    });

            assertThat(reports).allSatisfy(r -> assertThat(r.succeeded()).as(r.name() + ": " + r.failure()).isTrue());
            assertThat(read.connections()).as("round %d", round).isEqualTo(oneConnection.isPresent() ? 1 : 4);
            if (oneConnection.isEmpty()) {
                assertThat(read.moment()).as("a change number").hasValueSatisfying(m -> assertThat(Long.parseLong(m))
                        .isPositive());
                assertThat(reports.get(0).split()).as("round %d", round).isEqualTo(Split.RANGES);
                assertThat(reports.get(0).parts()).as("round %d", round).isBetween(2, 8);
            }
            assertThat(rows.get("sales").get()).as("every row of the moment once, round %d", round).isEqualTo(count);
            assertThat(sums.get("sales")).isEqualByComparingTo(sum);
            assertThat(rows.get("stores").get()).isEqualTo(7);
            if (rows.containsKey("per store")) {
                assertThat(rows.get("per store").get()).isEqualTo(7);
            }
            assertThat(((BigDecimal) single(writer, "SELECT COUNT(*) FROM sales")).longValue())
                    .as("the writer sees its own change").isEqualTo(count + 60_000 - 1000);
            return oneConnection;
        }
    }
}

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
package org.eclipse.daanse.sql.jdbc.consistent;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.api.generator.ConsistentReadGenerator;
import org.eclipse.daanse.sql.dialect.db.postgresql.PostgreSqlDialect;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead.Options;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead.Outcome;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead.Read;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * PostgreSQL hands the moment of the first connection to the others: reads on several connections run in parallel
 * and all see the rows as they were when the read opened, while another connection goes on writing and committing.
 */
@EnabledIfSystemProperty(named = "integration.docker", matches = "true")
class ConsistentReadPostgreSqlTest {

    static long count(Connection c, String table) throws Exception {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT count(*) FROM " + table)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    @Test
    void readsOnSeveralConnectionsAllSeeTheMomentTheReadOpened() throws Exception {
        try (PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine")) {
            pg.start();
            DataSource ds = TestDataSources.url(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            try (Connection writer = ds.getConnection(); Statement w = writer.createStatement()) {
                w.execute("CREATE TABLE sales AS SELECT g AS id FROM generate_series(1, 1000) g");
                w.execute("CREATE TABLE stores AS SELECT g AS id FROM generate_series(1, 10) g");
                ConsistentReadGenerator generator = new PostgreSqlDialect(DialectInitData.fromConnection(writer))
                        .consistentReadGenerator();

                try (ConsistentRead read = ConsistentRead.open(ds, generator, Options.parallel(4))) {
                    w.execute("INSERT INTO sales SELECT g FROM generate_series(1001, 1500) g");
                    w.execute("DELETE FROM stores WHERE id <= 3");

                    Set<String> backends = ConcurrentHashMap.newKeySet();
                    List<Read<Long>> reads = new ArrayList<>();
                    for (int i = 0; i < 12; i++) {
                        String table = i % 3 == 0 ? "stores" : "sales";
                        reads.add(new Read<>(table + i, c -> {
                            try (Statement s = c.createStatement();
                                    ResultSet rs = s.executeQuery("SELECT pg_backend_pid(), pg_sleep(0.05)")) {
                                rs.next();
                                backends.add(rs.getString(1));
                            }
                            return count(c, table);
                        }));
                    }
                    List<Outcome<Long>> outcomes = read.run(reads);

                    assertThat(read.connections()).isEqualTo(4);
                    assertThat(read.moment()).hasValueSatisfying(m -> assertThat(m).contains("-"));
                    assertThat(backends).as("the reads ran on several connections").hasSizeGreaterThan(1);
                    for (int i = 0; i < outcomes.size(); i++) {
                        assertThat(outcomes.get(i).value()).as(outcomes.get(i).name())
                                .isEqualTo(i % 3 == 0 ? 10L : 1000L);
                    }
                }
                assertThat(count(writer, "sales")).isEqualTo(1500L);
            }
        }
    }

    /** A joined connection whose read failed joins the moment again; the reads after it still see that moment. */
    @Test
    void aJoinedConnectionWhoseReadFailedJoinsTheMomentAgain() throws Exception {
        try (PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine")) {
            pg.start();
            DataSource ds = TestDataSources.url(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            try (Connection writer = ds.getConnection(); Statement w = writer.createStatement()) {
                w.execute("CREATE TABLE sales AS SELECT g AS id FROM generate_series(1, 100) g");
                ConsistentReadGenerator generator = new PostgreSqlDialect(DialectInitData.fromConnection(writer))
                        .consistentReadGenerator();
                try (ConsistentRead read = ConsistentRead.open(ds, generator, Options.parallel(2))) {
                    w.execute("INSERT INTO sales SELECT g FROM generate_series(101, 200) g");
                    List<Read<Long>> reads = new ArrayList<>();
                    for (int i = 0; i < 8; i++) {
                        reads.add(i == 1 ? new Read<>("missing", c -> count(c, "no_such_table"))
                                : new Read<>("sales" + i, c -> count(c, "sales")));
                    }
                    List<Outcome<Long>> outcomes = read.run(reads);

                    assertThat(outcomes.get(1).succeeded()).isFalse();
                    assertThat(outcomes.stream().filter(Outcome::succeeded).map(Outcome::value))
                            .as("every read that ran sees the moment").containsOnly(100L).hasSizeGreaterThanOrEqualTo(4);
                }
            }
        }
    }

    /**
     * The first connection holds the moment itself: a read that fails on it ends only its savepoint, so the reads
     * after it, on the same connection, still see the moment, and other connections can still join it.
     */
    @Test
    void theFirstConnectionKeepsTheMomentAfterAFailedRead() throws Exception {
        try (PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine")) {
            pg.start();
            DataSource ds = TestDataSources.url(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            try (Connection writer = ds.getConnection(); Statement w = writer.createStatement()) {
                w.execute("CREATE TABLE sales AS SELECT g AS id FROM generate_series(1, 100) g");
                ConsistentReadGenerator generator = new PostgreSqlDialect(DialectInitData.fromConnection(writer))
                        .consistentReadGenerator();
                try (ConsistentRead read = ConsistentRead.open(ds, generator, Options.parallel(1))) {
                    w.execute("INSERT INTO sales SELECT g FROM generate_series(101, 200) g");
                    List<Outcome<Long>> outcomes = read.run(List.of(new Read<>("missing", c -> count(c, "no_such_table")),
                            new Read<>("sales", c -> count(c, "sales"))));

                    assertThat(outcomes.get(0).succeeded()).isFalse();
                    assertThat(outcomes.get(1).value()).as("the moment, on the same connection").isEqualTo(100L);
                    assertThat(read.moment()).hasValueSatisfying(moment -> {
                        try (Connection late = ds.getConnection(); Statement l = late.createStatement()) {
                            late.setAutoCommit(false);
                            for (String sql : generator.join(moment)) {
                                l.execute(sql);
                            }
                            assertThat(count(late, "sales")).as("a connection joining later").isEqualTo(100L);
                            late.rollback();
                        } catch (Exception e) {
                            throw new AssertionError(e);
                        }
                    });
                }
            }
        }
    }
}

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
import static org.assertj.core.api.Assertions.catchThrowable;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.db.postgresql.PostgreSqlDialect;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead.Options;
import org.eclipse.daanse.sql.jdbc.extract.common.ParallelExtract.Report;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * How a run on PostgreSQL ends when something fails: a failed statement, a statement that runs too long, a close or
 * an interrupt from outside, a connection lost. Every time the run returns, the failure is reported, and no reader
 * thread is left.
 */
@EnabledIfSystemProperty(named = "integration.docker", matches = "true")
class ParallelExtractFailurePostgreSqlTest {

    private static final TableReference SALES = new TableReference("sales");
    private static final TableReference STORES = new TableReference("stores");

    private static PostgreSQLContainer<?> pg;
    private static DataSource ds;
    private static PostgreSqlDialect dialect;

    @BeforeAll
    static void start() throws Exception {
        pg = new PostgreSQLContainer<>("postgres:16-alpine");
        pg.start();
        ds = TestDataSources.url(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE sales AS SELECT g AS id, g % 7 AS store FROM generate_series(1, 300000) g");
            s.execute("CREATE TABLE stores AS SELECT g AS id, 'store ' || g AS name FROM generate_series(0, 6) g");
            s.execute("ANALYZE");
            dialect = new PostgreSqlDialect(DialectInitData.fromConnection(c));
        }
    }

    @AfterAll
    static void stop() {
        if (pg != null) {
            pg.stop();
        }
    }

    /**
     * Two statements fail. On the first connection, whose transaction is the moment, a failure ends only its
     * savepoint; a joined connection joins the moment again. Either way the tables are read as of the moment.
     */
    @Test
    void failedStatementsLeaveTheMomentToTheOtherReads() throws Exception {
        try (Connection writer = ds.getConnection(); Statement w = writer.createStatement();
                ConsistentRead read = ConsistentRead.open(ds, dialect.consistentReadGenerator(), Options.parallel(2))) {
            w.execute("INSERT INTO stores VALUES (7, 'later')");
            Map<String, AtomicLong> rows = new ConcurrentHashMap<>();
            List<Report> reports = ParallelExtract.run(read, dialect,
                    List.of(new StatementRead("bad", "SELECT 1 / 0"), new StatementRead("bad too", "SELECT 1 / 0"),
                            TableRead.of(SALES), TableRead.of(STORES)),
                    ParallelExtract.Options.parts(1), counting(rows));

            assertThat(reports.get(0).failure()).isInstanceOf(SQLException.class);
            assertThat(reports.get(1).failure()).isInstanceOf(SQLException.class);
            assertThat(reports.subList(2, 4)).allSatisfy(r -> assertThat(r.succeeded()).as(r.name()).isTrue());
            assertThat(rows.get("sales").get()).isEqualTo(300_000);
            assertThat(rows.get("stores").get()).as("the row written after the moment is not seen").isEqualTo(7);
            w.execute("DELETE FROM stores WHERE id = 7");
        }
    }

    @Test
    void aStatementThatRunsTooLongIsEndedByTheTimeLimit() throws Exception {
        long start = System.nanoTime();
        try (ConsistentRead read = ConsistentRead.open(ds, dialect.consistentReadGenerator(),
                Options.parallel(2).withQueryTimeout(Duration.ofSeconds(1)))) {
            Map<String, AtomicLong> rows = new ConcurrentHashMap<>();
            List<Report> reports = ParallelExtract.run(read, dialect,
                    List.of(new StatementRead("slow", "SELECT pg_sleep(60)"), TableRead.of(STORES)),
                    ParallelExtract.Options.parts(1), counting(rows));

            assertThat(reports.get(0).failure()).isInstanceOf(SQLException.class);
            assertThat(reports.get(1).succeeded()).isTrue();
            assertThat(rows.get("stores").get()).isEqualTo(7);
        }
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(20));
        assertThat(readerThreads()).isZero();
    }

    /** A close from another thread ends the parts between two batches, and the run returns their failure. */
    @Test
    void aCloseDuringARunEndsItsParts() throws Exception {
        CountDownLatch reading = new CountDownLatch(1);
        ConsistentRead read = ConsistentRead.open(ds, dialect.consistentReadGenerator(), Options.parallel(2));
        Thread closer = Thread.ofPlatform().start(() -> {
            try {
                reading.await();
                read.close();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        long start = System.nanoTime();
        List<Report> reports = ParallelExtract.run(read, dialect, List.of(TableRead.of(SALES)),
                ParallelExtract.Options.parts(2).withFetchSize(1_000).withBatchSize(1_000), slow(reading));
        closer.join(30_000);

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(20));
        assertThat(reports.get(0).succeeded()).isFalse();
        assertThat(readerThreads()).isZero();
        read.close();
    }

    /** An interrupt of the thread that runs the read ends it with an InterruptedException. */
    @Test
    void anInterruptEndsTheRun() throws Exception {
        CountDownLatch reading = new CountDownLatch(1);
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        try (ConsistentRead read = ConsistentRead.open(ds, dialect.consistentReadGenerator(), Options.parallel(2))) {
            Thread runner = Thread.ofPlatform().start(() -> {
                try {
                    ParallelExtract.run(read, dialect, List.of(TableRead.of(SALES)),
                            ParallelExtract.Options.parts(2).withFetchSize(1_000).withBatchSize(1_000), slow(reading));
                } catch (Throwable t) {
                    thrown.set(t);
                }
            });
            assertThat(reading.await(30, TimeUnit.SECONDS)).isTrue();
            long start = System.nanoTime();
            runner.interrupt();
            runner.join(30_000);

            assertThat(runner.isAlive()).isFalse();
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(20));
            assertThat(thrown.get()).isInstanceOf(InterruptedException.class);
            assertThat(readerThreads()).isZero();
        }
    }

    /**
     * The server ends every connection of the read in the middle of a part of the sales: the run returns, the parts
     * read then fail, and the parts left waiting fail as having no connection left.
     */
    @Test
    void aLostConnectionFailsItsReadsAndTheRunReturns() throws Exception {
        ConsistentRead read = ConsistentRead.open(ds, dialect.consistentReadGenerator(), Options.parallel(2));
        try (Connection admin = ds.getConnection(); Statement a = admin.createStatement()) {
            CountDownLatch once = new CountDownLatch(1);
            List<Report> reports = ParallelExtract.run(read, dialect,
                    List.of(TableRead.of(SALES).parts(4), TableRead.of(STORES)),
                    ParallelExtract.Options.parts(2).withFetchSize(1_000).withBatchSize(1_000), (source, part, columns) -> batch -> {
                        if (source.equals(SALES.name()) && once.getCount() > 0) {
                            once.countDown();
                            synchronized (a) {
                                a.execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = "
                                        + "current_database() AND pid <> pg_backend_pid() AND backend_type = 'client backend'");
                            }
                        }
                    });

            assertThat(reports.get(0).succeeded()).isFalse();
            Throwable failure = reports.get(0).failure();
            List<String> messages = new ArrayList<>();
            messages.add(String.valueOf(failure.getMessage()));
            for (Throwable t : failure.getSuppressed()) {
                messages.add(String.valueOf(t.getMessage()));
            }
            assertThat(messages).as("the parts left waiting have no connection left")
                    .anyMatch(m -> m.contains("no connection was left"));
        }
        catchThrowable(read::close);
        assertThat(readerThreads()).isZero();
    }

    private static Sinks counting(Map<String, AtomicLong> rows) {
        return (source, part, columns) -> batch -> rows.computeIfAbsent(source, k -> new AtomicLong())
                .addAndGet(batch.rows());
    }

    /** A sink that takes a while per batch and says when the first batch came. */
    private static Sinks slow(CountDownLatch reading) {
        return (source, part, columns) -> batch -> {
            reading.countDown();
            Thread.sleep(20);
        };
    }

    /** The reader threads still alive, after they had a moment to end. */
    private static long readerThreads() throws InterruptedException {
        long alive = 0;
        for (int i = 0; i < 50; i++) {
            alive = Thread.getAllStackTraces().keySet().stream()
                    .filter(t -> t.getName().startsWith("consistent-read")).count();
            if (alive == 0) {
                break;
            }
            Thread.sleep(100);
        }
        return alive;
    }
}

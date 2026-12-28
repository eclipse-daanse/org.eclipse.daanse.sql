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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.api.generator.ConsistentReadGenerator;
import org.eclipse.daanse.sql.dialect.db.duckdb.DuckDbDialect;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead.Options;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead.Outcome;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead.Read;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * DuckDB holds a moment on one connection: every read of a consistent read sees the rows as they were when it
 * opened, while another connection goes on writing.
 */
class ConsistentReadDuckDbTest {

    @TempDir
    Path dir;

    static long count(Connection c, String table) throws Exception {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT count(*) FROM " + table)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    @Test
    void everyReadSeesTheRowsAsTheyWereWhenTheReadOpened() throws Exception {
        DataSource ds = TestDataSources.url("jdbc:duckdb:" + dir.resolve("db.duckdb"), null, null);
        try (Connection writer = ds.getConnection(); Statement w = writer.createStatement()) {
            w.execute("CREATE TABLE sales AS SELECT range AS id FROM range(100)");
            w.execute("CREATE TABLE stores AS SELECT range AS id FROM range(5)");
            ConsistentReadGenerator generator = new DuckDbDialect(DialectInitData.fromConnection(writer))
                    .consistentReadGenerator();

            try (ConsistentRead read = ConsistentRead.open(ds, generator, Options.parallel(4))) {
                w.execute("INSERT INTO sales SELECT range FROM range(100, 150)");
                w.execute("DELETE FROM stores WHERE id < 2");

                List<Outcome<Long>> outcomes = read.run(List.of(new Read<>("sales", c -> count(c, "sales")),
                        new Read<>("stores", c -> count(c, "stores")), new Read<>("sales again", c -> count(c, "sales"))));

                assertThat(read.consistent()).isTrue();
                assertThat(read.connections()).as("DuckDB cannot hand a moment to another connection").isEqualTo(1);
                assertThat(read.moment()).isPresent();
                assertThat(outcomes).extracting(Outcome::name).containsExactly("sales", "stores", "sales again");
                assertThat(outcomes).extracting(Outcome::value).as("the rows when the read opened")
                        .containsExactly(100L, 5L, 100L);
            }
            assertThat(count(writer, "sales")).as("what the writer left").isEqualTo(150L);
        }
    }

    /** A failed read leaves the transaction of the one connection unusable; the reads after it say so. */
    @Test
    void aFailedReadIsReportedAndTheOthersAreNotLost() throws Exception {
        DataSource ds = TestDataSources.url("jdbc:duckdb:" + dir.resolve("fail.duckdb"), null, null);
        try (Connection writer = ds.getConnection(); Statement w = writer.createStatement()) {
            w.execute("CREATE TABLE sales AS SELECT range AS id FROM range(10)");
            ConsistentReadGenerator generator = new DuckDbDialect(DialectInitData.fromConnection(writer))
                    .consistentReadGenerator();
            try (ConsistentRead read = ConsistentRead.open(ds, generator, Options.parallel(1))) {
                List<Outcome<Long>> outcomes = read.run(List.of(new Read<>("sales", c -> count(c, "sales")),
                        new Read<>("missing", c -> count(c, "no_such_table")),
                        new Read<>("sales later", c -> count(c, "sales"))));

                assertThat(outcomes.get(0).value()).isEqualTo(10L);
                assertThat(outcomes.get(1).succeeded()).isFalse();
                assertThat(outcomes.get(2).succeeded()).as("no connection is left on the moment").isFalse();
                assertThat(outcomes.get(2).failure()).hasMessageContaining("no connection was left");
            }
        }
    }

    @Test
    void readsRunOnVirtualThreadsWhenAskedFor() throws Exception {
        DataSource ds = TestDataSources.url("jdbc:duckdb:" + dir.resolve("virtual.duckdb"), null, null);
        try (Connection writer = ds.getConnection(); Statement w = writer.createStatement()) {
            w.execute("CREATE TABLE sales AS SELECT range AS id FROM range(10)");
            ConsistentReadGenerator generator = new DuckDbDialect(DialectInitData.fromConnection(writer))
                    .consistentReadGenerator();
            for (boolean virtual : new boolean[] { false, true }) {
                Options options = virtual ? Options.parallel(1).onVirtualThreads() : Options.parallel(1);
                try (ConsistentRead read = ConsistentRead.open(ds, generator, options)) {
                    List<Outcome<Boolean>> outcomes = read.run(List.of(new Read<>("thread", c -> {
                        count(c, "sales");
                        return Thread.currentThread().isVirtual();
                    })));
                    assertThat(outcomes.get(0).value()).as("virtual %s", virtual).isEqualTo(virtual);
                }
            }
        }
    }

    /**
     * A database whose statements name the moment: every connection reads it, none joins. A source that cannot name it
     * sends the reads to the first connection, which still sees the rows as they were when the read opened. The
     * moment here is a second table, so that a statement on it is told apart from one on the table itself.
     */
    @Test
    void statementsNameTheMomentUntilTheReadChangesToOneConnection() throws Exception {
        DataSource ds = TestDataSources.url("jdbc:duckdb:" + dir.resolve("statements.duckdb"), null, null);
        try (Connection writer = ds.getConnection(); Statement w = writer.createStatement()) {
            w.execute("CREATE TABLE sales AS SELECT range AS id FROM range(100)");
            w.execute("CREATE TABLE sales_at_m7 AS SELECT range AS id FROM range(7)");
            ConsistentReadGenerator inStatements = new ConsistentReadGenerator() {
                @Override
                public Sharing sharing() {
                    return Sharing.STATEMENTS;
                }

                @Override
                public Optional<String> momentQuery() {
                    // the transaction id starts the transaction, and with it the moment; a constant would not
                    return Optional.of("SELECT CASE WHEN txid_current() >= 0 THEN 'm7' END");
                }

                @Override
                public String tableAt(String table, String moment) {
                    return table + "_at_" + moment;
                }
            };

            try (ConsistentRead read = ConsistentRead.open(ds, inStatements, Options.parallel(3))) {
                w.execute("INSERT INTO sales SELECT range FROM range(100, 150)");

                assertThat(read.momentInStatements()).isTrue();
                assertThat(read.connections()).as("every connection reads the moment").isEqualTo(3);
                assertThat(read.moment()).hasValue("m7");
                assertThat(read.run(List.of(new Read<>("at", c -> count(c, read.tableAt("sales"))))))
                        .extracting(Outcome::value).as("the table as of the moment").containsExactly(7L);

                read.toOneConnection();

                assertThat(read.momentInStatements()).isFalse();
                assertThat(read.connections()).isEqualTo(1);
                assertThat(read.moment()).isEmpty();
                assertThat(read.consistent()).isTrue();
                assertThat(read.tableAt("sales")).isEqualTo("sales");
                assertThat(read.run(List.of(new Read<>("sales", c -> count(c, "sales")),
                        new Read<>("again", c -> count(c, "sales"))))).extracting(Outcome::value)
                        .as("the rows when the read opened").containsExactly(100L, 100L);
                assertThatThrownBy(read::toOneConnection).isInstanceOf(IllegalStateException.class);
            }
            assertThat(count(writer, "sales")).as("what the writer left").isEqualTo(150L);
        }
    }

    @Test
    void aDatabaseWithoutAFixedMomentIsRefusedUnlessAskedFor() throws Exception {
        DataSource ds = TestDataSources.url("jdbc:duckdb:" + dir.resolve("none.duckdb"), null, null);
        ConsistentReadGenerator none = new ConsistentReadGenerator() {
        };
        assertThatThrownBy(() -> ConsistentRead.open(ds, none, Options.parallel(2)))
                .isInstanceOf(SQLFeatureNotSupportedException.class).hasMessageContaining("no fixed moment");
        try (ConsistentRead read = ConsistentRead.open(ds, none, Options.parallel(2).allowingInconsistent())) {
            assertThat(read.consistent()).isFalse();
            assertThat(read.connections()).isEqualTo(2);
        }
    }
}

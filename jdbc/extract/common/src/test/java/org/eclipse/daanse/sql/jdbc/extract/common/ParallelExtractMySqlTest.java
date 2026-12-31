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

import org.eclipse.daanse.sql.dialect.api.Dialect;
import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.db.mariadb.MariaDBDialect;
import org.eclipse.daanse.sql.dialect.db.mysql.MySqlDialect;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead.Options;
import org.eclipse.daanse.sql.jdbc.extract.common.ParallelExtract.Report;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.containers.MySQLContainer;

/**
 * MySQL and MariaDB, read by a user who may only select: the moment is a transaction with its snapshot on one
 * connection, so every table and statement shows the rows of one moment while another connection writes.
 */
@EnabledIfSystemProperty(named = "integration.docker", matches = "true")
class ParallelExtractMySqlTest {

    static Object single(Connection c, String sql) throws Exception {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getObject(1);
        }
    }

    private static JdbcDatabaseContainer<?> container(String image) {
        JdbcDatabaseContainer<?> db = image.startsWith("mysql") ? new MySQLContainer<>(image) : new MariaDBContainer<>(image);
        return db.withDatabaseName("shop").withUsername("owner").withPassword("owner");
    }

    private static Dialect dialect(String image, Connection c) throws Exception {
        DialectInitData init = DialectInitData.fromConnection(c);
        return image.startsWith("mysql") ? new MySqlDialect(init) : new MariaDBDialect(init);
    }

    /** The owner fills two tables; a user who may only select them is made by the administrator. */
    private static DataSource fill(JdbcDatabaseContainer<?> db) throws Exception {
        DataSource owner = TestDataSources.url(db.getJdbcUrl(), "owner", "owner");
        try (Connection c = owner.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE d (n INT)");
            s.execute("INSERT INTO d VALUES (0), (1), (2), (3), (4), (5), (6), (7), (8), (9)");
            s.execute("CREATE TABLE sales (id BIGINT PRIMARY KEY, store INT, amount DECIMAL(10,2))");
            s.execute("INSERT INTO sales SELECT g, g % 7, g % 100 FROM (SELECT 1 + a.n + 10 * b.n + 100 * c2.n + 1000 * e.n "
                    + "+ 10000 * f.n + 100000 * h.n AS g FROM d a, d b, d c2, d e, d f, d h) x WHERE g <= 200000");
            s.execute("CREATE TABLE stores (id INT PRIMARY KEY, name VARCHAR(20))");
            s.execute("INSERT INTO stores SELECT n, CONCAT('store ', n) FROM d WHERE n < 7");
            s.execute("ANALYZE TABLE sales, stores");
        }
        try (Connection c = TestDataSources.url(db.getJdbcUrl(), "root", "owner").getConnection();
                Statement s = c.createStatement()) {
            s.execute("CREATE USER 'reader'@'%' IDENTIFIED BY 'reader'");
            s.execute("GRANT SELECT ON shop.* TO 'reader'@'%'");
        }
        return owner;
    }

    @ParameterizedTest
    @ValueSource(strings = { "mysql:8.4", "mariadb:11.4" })
    void aReaderWhoMayOnlySelectReadsEveryTableOnOneMoment(String image) throws Exception {
        try (JdbcDatabaseContainer<?> db = container(image)) {
            db.start();
            DataSource owner = fill(db);
            DataSource reader = TestDataSources.url(db.getJdbcUrl(), "reader", "reader");
            try (Connection writer = owner.getConnection(); Statement w = writer.createStatement()) {
                long bigCount = ((Number) single(writer, "SELECT count(*) FROM sales WHERE store <> 3 AND amount > 50"))
                        .longValue();
                BigDecimal bigSum = (BigDecimal) single(writer,
                        "SELECT sum(amount) FROM sales WHERE store <> 3 AND amount > 50");
                Dialect dialect = dialect(image, writer);

                try (ConsistentRead read = ConsistentRead.open(reader, dialect.consistentReadGenerator(),
                        Options.parallel(4))) {
                    assertThat(read.consistent()).isTrue();
                    assertThat(read.connections()).as("the snapshot stays on one connection").isEqualTo(1);
                    w.execute("INSERT INTO sales SELECT id + 200000, store, 99 FROM sales WHERE id <= 60000");
                    w.execute("DELETE FROM sales WHERE id <= 1000");
                    w.execute("UPDATE stores SET name = 'renamed'");

                    Map<String, AtomicLong> rows = new ConcurrentHashMap<>();
                    Map<String, BigDecimal> sums = new ConcurrentHashMap<>();
                    List<Report> reports = ParallelExtract.run(read, dialect, List.of(
                            TableRead.of(new TableReference("sales")).named("big").columns("id", "amount")
                                    .filter("t.store <> 3 AND amount > 50").keyColumn("id"),
                            TableRead.of(new TableReference("stores")),
                            new StatementRead("per store", "SELECT store, sum(amount) FROM sales GROUP BY store")),
                            ParallelExtract.Options.parts(4), (query, part, columns) -> batch -> {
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
                            });

                    assertThat(reports).allSatisfy(r -> assertThat(r.succeeded()).as(r.name()).isTrue());
                    assertThat(rows.get("big").get()).as("rows of the moment").isEqualTo(bigCount);
                    assertThat(sums.get("big")).isEqualByComparingTo(bigSum);
                    assertThat(rows.get("stores").get()).isEqualTo(7);
                    assertThat(rows.get("per store").get()).isEqualTo(7);
                }
            }
        }
    }

    /** A reader sees the size of what it may read, and the extract reads on its moment without being allowed less. */
    @ParameterizedTest
    @ValueSource(strings = { "mysql:8.4", "mariadb:11.4" })
    void theExtractReadsOnTheMomentAndKnowsTheSizes(String image) throws Exception {
        try (JdbcDatabaseContainer<?> db = container(image)) {
            db.start();
            fill(db);
            DataSource reader = TestDataSources.url(db.getJdbcUrl(), "reader", "reader");
            Dialect dialect;
            try (Connection c = reader.getConnection(); Statement s = c.createStatement();
                    ResultSet rs = s.executeQuery(
                            new MySqlDialect().tableStatisticsGenerator().estimateQuery(new TableReference("sales")).get())) {
                assertThat(rs.next()).as("the table is in the reader's information schema").isTrue();
                assertThat(rs.getLong(1)).as("rows").isPositive();
                assertThat(rs.getLong(2)).as("bytes").isPositive();
                dialect = dialect(image, c);
            }

            Map<String, AtomicLong> rows = new ConcurrentHashMap<>();
            ExtractResult result = Extract.from(reader, dialect).table(new TableReference("sales"))
                    .table(new TableReference("stores")).into(new ExtractTarget() {
                        @Override
                        public BatchSink open(String source, int part, Columns columns) {
                            return batch -> rows.computeIfAbsent(source, k -> new AtomicLong()).addAndGet(batch.rows());
                        }
                    }).run();

            assertThat(rows.get("sales").get()).isEqualTo(200000);
            assertThat(rows.get("stores").get()).isEqualTo(7);
            assertThat(result.moment()).as("one connection holds the moment").contains("one connection");
        }
    }
}

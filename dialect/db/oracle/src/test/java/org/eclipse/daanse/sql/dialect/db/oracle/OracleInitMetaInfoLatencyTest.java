/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.daanse.sql.dialect.db.oracle;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.db.oracle.metadata.OracleMetadataProvider;
import org.eclipse.daanse.sql.jdbc.api.DatabaseService;
import org.eclipse.daanse.sql.jdbc.api.MetadataScope;
import org.eclipse.daanse.sql.jdbc.impl.DatabaseServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.testcontainers.containers.OracleContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * A measurement, not a check: how long {@code createMetaInfo} takes against the lightweight reads of a dialect's
 * initialization on Oracle XE 21c. It starts a container of its own and only prints, so it runs on request alone,
 * with {@code -Dlatency=true}, not with the build nor with the tests in Docker.
 */
@EnabledIfSystemProperty(named = "latency", matches = "true")
@Testcontainers
class OracleInitMetaInfoLatencyTest {

    @Container
    @SuppressWarnings("resource")
    static final OracleContainer CONTAINER = new OracleContainer("gvenzl/oracle-xe:21-slim-faststart")
            .withUsername("rt").withPassword("rt");

    private static String jdbcUrl;
    private final DatabaseService service = new DatabaseServiceImpl();

    @Test
    void measure() throws SQLException {
        jdbcUrl = CONTAINER.getJdbcUrl();
        DataSource ds = ds();
        System.out.println();
        System.out.println("=== Oracle XE 21c: createMetaInfo() vs lightweight dialect-init reads ===");
        System.out.printf("%-30s %15s %15s %10s%n", "scenario", "createMetaInfo", "dialect-init", "ratio");

        for (int n : new int[] { 0, 10, 100 }) {
            resetSchema();
            populate(n);
            for (int i = 0; i < 2; i++) {
                runMetaInfo(ds);
                lightweight(ds);
            }
            long meta = bestOf(3, () -> runMetaInfo(ds));
            long light = bestOf(3, () -> lightweight(ds));
            System.out.printf("%-30s %12.3f ms %12.3f ms %8.1fx%n", n + " tables", meta / 1_000_000.0,
                    light / 1_000_000.0, light == 0 ? 0.0 : (double) meta / light);
        }
        System.out.println();
    }

    private void runMetaInfo(DataSource ds) throws SQLException {
        try (Connection c = ds.getConnection()) {
            service.createMetaInfo(c, new OracleMetadataProvider(
                    MetadataScope.USER));
        }
    }

    private DataSource ds() {
        return new DataSource() {
            @Override
            public Connection getConnection() throws SQLException {
                return DriverManager.getConnection(jdbcUrl, "rt", "rt");
            }

            @Override
            public Connection getConnection(String u, String p) throws SQLException {
                return DriverManager.getConnection(jdbcUrl, u, p);
            }

            @Override
            public PrintWriter getLogWriter() {
                return null;
            }

            @Override
            public void setLogWriter(PrintWriter w) {
            }

            @Override
            public void setLoginTimeout(int s) {
            }

            @Override
            public int getLoginTimeout() {
                return 0;
            }

            @Override
            public Logger getParentLogger() {
                return null;
            }

            @Override
            public <T> T unwrap(Class<T> i) {
                return null;
            }

            @Override
            public boolean isWrapperFor(Class<?> i) {
                return false;
            }
        };
    }

    private static void lightweight(DataSource ds) throws SQLException {
        try (Connection c = ds.getConnection()) {
            DatabaseMetaData md = c.getMetaData();
            md.getIdentifierQuoteString();
            md.getDatabaseProductName();
            md.getDatabaseProductVersion();
            md.getDatabaseMajorVersion();
            md.getDatabaseMinorVersion();
            md.isReadOnly();
            md.getMaxColumnNameLength();
            md.getSQLKeywords();
            for (int t : new int[] { ResultSet.TYPE_FORWARD_ONLY, ResultSet.TYPE_SCROLL_INSENSITIVE,
                    ResultSet.TYPE_SCROLL_SENSITIVE }) {
                for (int conc : new int[] { ResultSet.CONCUR_READ_ONLY,
                        ResultSet.CONCUR_UPDATABLE }) {
                    md.supportsResultSetConcurrency(t, conc);
                }
            }
        }
    }

    @FunctionalInterface
    private interface SqlRunnable {
        void run() throws SQLException;
    }

    private static long bestOf(int rounds, SqlRunnable r) throws SQLException {
        long best = Long.MAX_VALUE;
        for (int i = 0; i < rounds; i++) {
            long t0 = System.nanoTime();
            r.run();
            long t = System.nanoTime() - t0;
            if (t < best)
                best = t;
        }
        return best;
    }

    private static void resetSchema() throws SQLException {
        try (Connection c = DriverManager.getConnection(jdbcUrl, "rt", "rt")) {
            // Collect first, then drop — Oracle stream-closes quickly when DDL runs on
            // the same connection mid-iteration.
            List<String> tables = new ArrayList<>();
            try (Statement s2 = c.createStatement();
                    ResultSet rs = s2.executeQuery("SELECT table_name FROM user_tables")) {
                while (rs.next())
                    tables.add(rs.getString(1));
            }
            try (Statement s = c.createStatement()) {
                for (String t : tables) {
                    try {
                        s.execute("DROP TABLE \"" + t + "\" CASCADE CONSTRAINTS");
                    } catch (SQLException ignore) {
                        /* best-effort */ }
                }
            }
        }
    }

    private static void populate(int n) throws SQLException {
        if (n == 0)
            return;
        try (Connection c = DriverManager.getConnection(jdbcUrl, "rt", "rt"); Statement s = c.createStatement()) {
            for (int i = 0; i < n; i++) {
                s.execute("CREATE TABLE T_" + i + " (ID NUMBER(10) PRIMARY KEY, NAME VARCHAR2(50),"
                        + " VAL NUMBER(12,3), BIRTHDAY DATE, CREATED TIMESTAMP)");
                if (i > 0) {
                    s.execute("ALTER TABLE T_" + i + " ADD CONSTRAINT FK_" + i + " FOREIGN KEY (ID) REFERENCES T_"
                            + (i - 1) + "(ID)");
                }
                s.execute("CREATE INDEX IDX_" + i + "_NAME ON T_" + i + "(NAME)");
            }
        }
    }
}

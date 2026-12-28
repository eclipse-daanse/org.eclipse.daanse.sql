/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.daanse.sql.jdbc.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.jdbc.api.MetadataProvider;
import org.eclipse.daanse.sql.jdbc.api.SchemaFilter;
import org.eclipse.daanse.sql.jdbc.api.meta.MetaInfo;
import org.eclipse.daanse.sql.jdbc.api.schema.ColumnPrivilege;
import org.eclipse.daanse.sql.model.schema.ColumnDefinition;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** A snapshot read on several connections is the one read on one. */
class DatabaseServiceReadsOnSeveralConnectionsH2Test {

    private static final String URL = "jdbc:h2:mem:severalConnections;DB_CLOSE_DELAY=-1";

    private static final List<String> SCHEMAS = List.of("S1", "S2", "S3", "S4", "S5", "S6");

    private static Connection connection;

    private final DatabaseServiceImpl service = new DatabaseServiceImpl();

    @BeforeAll
    static void setUp() throws SQLException {
        connection = DriverManager.getConnection(URL, "sa", "");
        try (Statement statement = connection.createStatement()) {
            for (String schema : SCHEMAS) {
                statement.execute("CREATE SCHEMA " + schema);
                statement.execute("CREATE TABLE " + schema + ".DEPT (ID INT PRIMARY KEY, NAME VARCHAR(40))");
                statement.execute("CREATE TABLE " + schema + ".EMP (ID INT PRIMARY KEY, DEPT_ID INT, "
                        + "CONSTRAINT FK_" + schema + " FOREIGN KEY (DEPT_ID) REFERENCES " + schema + ".DEPT(ID))");
                statement.execute("CREATE INDEX IX_" + schema + " ON " + schema + ".EMP (DEPT_ID)");
            }
        }
    }

    @AfterAll
    static void tearDown() throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("DROP ALL OBJECTS");
        }
        connection.close();
    }

    @Test
    void severalConnectionsReadTheSnapshotOfOne() throws SQLException {
        MetaInfo one = service.createMetaInfo(connection, new PerSchema(null, null), false, SchemaFilter.EVERY_SCHEMA);
        Source source = new Source();
        PerSchema provider = new PerSchema(new CountDownLatch(2), null);

        MetaInfo several = service.createMetaInfo(connection, provider, false, SchemaFilter.EVERY_SCHEMA, source, 4);

        assertThat(several).isEqualTo(one);
        assertThat(one.structureInfo().columns()).filteredOn(c -> c.column().table()
                .flatMap(t -> t.schema()).map(s -> SCHEMAS.contains(s.name())).orElse(false))
                .hasSize(SCHEMAS.size() * 4);
        assertThat(provider.met).as("two schemas read at once").isTrue();
        assertThat(provider.connections).hasSizeBetween(2, 4).contains(connection);
        assertThat(provider.tablesAsked).hasSize(SCHEMAS.size() * 2);
        assertThat(source.handedOut).hasSizeBetween(1, 3).allMatch(DatabaseServiceReadsOnSeveralConnectionsH2Test::closed);
        assertThat(connection.isClosed()).isFalse();
    }

    @Test
    void aSourceWithoutConnectionsLeavesTheReadingOnOne() throws SQLException {
        MetaInfo one = service.createMetaInfo(connection, new PerSchema(null, null), false, SchemaFilter.EVERY_SCHEMA);
        PerSchema provider = new PerSchema(null, null);

        MetaInfo several = service.createMetaInfo(connection, provider, false, SchemaFilter.EVERY_SCHEMA,
                new Source(0), 4);

        assertThat(several).isEqualTo(one);
        assertThat(provider.connections).containsExactly(connection);
    }

    @Test
    void aSchemaThatFailsFailsTheReadingAndClosesTheFurtherConnections() throws SQLException {
        Source source = new Source();

        assertThatThrownBy(() -> service.createMetaInfo(connection, new PerSchema(null, "S3"), false,
                SchemaFilter.EVERY_SCHEMA, source, 3)).isInstanceOf(SQLException.class)
                .hasMessage("columns of S3 not read");

        assertThat(source.handedOut).allMatch(DatabaseServiceReadsOnSeveralConnectionsH2Test::closed);
        assertThat(connection.isClosed()).isFalse();
    }

    @Test
    void parallelismBelowOneIsRefused() {
        assertThatThrownBy(() -> service.createMetaInfo(connection, new PerSchema(null, null), false,
                SchemaFilter.EVERY_SCHEMA, new Source(), 0)).isInstanceOf(IllegalArgumentException.class);
    }

    private static boolean closed(Connection c) {
        try {
            return c.isClosed();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Reads the columns schema by schema and the column privileges table by table, through JDBC on the
     * connection it is given, and notes the connections.
     */
    private static final class PerSchema implements MetadataProvider {

        private final DatabaseServiceImpl jdbc = new DatabaseServiceImpl();
        private final CountDownLatch meeting;
        private final String failing;
        private final Set<Connection> connections = ConcurrentHashMap.newKeySet();
        private final Set<String> tablesAsked = ConcurrentHashMap.newKeySet();
        private volatile boolean met;

        /**
         * @param meeting where given, the reads of the columns wait for each other until it opens
         * @param failing the schema whose columns fail, or {@code null}
         */
        PerSchema(CountDownLatch meeting, String failing) {
            this.meeting = meeting;
            this.failing = failing;
        }

        @Override
        public Optional<List<ColumnDefinition>> getAllColumnDefinitions(Connection c, String catalog,
                String schemaPattern, String tableNamePattern, String columnNamePattern) throws SQLException {
            connections.add(c);
            if (meeting != null) {
                meeting.countDown();
                try {
                    met |= meeting.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (schemaPattern != null && schemaPattern.equals(failing)) {
                throw new SQLException("columns of " + failing + " not read");
            }
            return Optional.of(jdbc.getColumnDefinitions(c, MetadataProvider.EMPTY, catalog, schemaPattern,
                    tableNamePattern, columnNamePattern));
        }

        @Override
        public Optional<List<ColumnPrivilege>> getColumnPrivileges(Connection c, String catalog, String schema,
                String tableName, String columnNamePattern) {
            connections.add(c);
            if (SCHEMAS.contains(schema)) {
                tablesAsked.add(schema + "." + tableName);
            }
            return Optional.of(List.of());
        }
    }

    /** Connections to the test database, at most {@code limit}; notes those it hands out. */
    private static final class Source implements DataSource {

        private final int limit;
        private final List<Connection> handedOut = new CopyOnWriteArrayList<>();

        Source() {
            this(Integer.MAX_VALUE);
        }

        Source(int limit) {
            this.limit = limit;
        }

        @Override
        public Connection getConnection() throws SQLException {
            if (handedOut.size() >= limit) {
                throw new SQLException("no connection left");
            }
            Connection c = DriverManager.getConnection(URL, "sa", "");
            handedOut.add(c);
            return c;
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return getConnection();
        }

        @Override
        public PrintWriter getLogWriter() {
            return null;
        }

        @Override
        public void setLogWriter(PrintWriter out) {
        }

        @Override
        public void setLoginTimeout(int seconds) {
        }

        @Override
        public int getLoginTimeout() {
            return 0;
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException();
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            throw new SQLException("not a wrapper");
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) {
            return false;
        }
    }
}

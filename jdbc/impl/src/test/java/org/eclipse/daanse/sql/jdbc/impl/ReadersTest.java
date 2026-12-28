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
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import java.util.stream.IntStream;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ReadersTest {

    private static final String URL = "jdbc:h2:mem:readers;DB_CLOSE_DELAY=-1";

    private Connection first;
    private final Source source = new Source();

    @BeforeEach
    void open() throws SQLException {
        first = DriverManager.getConnection(URL, "sa", "");
    }

    @AfterEach
    void close() throws SQLException {
        first.close();
    }

    @Test
    void theResultsKeepTheOrderOfTheParts() throws SQLException {
        List<Integer> items = IntStream.range(0, 40).boxed().toList();
        try (Readers readers = new Readers(first, first.getMetaData(), source, 4)) {
            List<Integer> doubled = readers.each(items, (lane, i) -> {
                pause((40 - i) % 7);
                return i * 2;
            });
            assertThat(doubled).isEqualTo(items.stream().map(i -> i * 2).toList());
        }
    }

    @Test
    void aConnectionIsReadOnByOneThreadAtATimeAndNoMoreThanTheParallelism() throws SQLException {
        Set<Connection> busy = ConcurrentHashMap.newKeySet();
        Set<Connection> used = ConcurrentHashMap.newKeySet();
        AtomicInteger most = new AtomicInteger();
        try (Readers readers = new Readers(first, first.getMetaData(), source, 3)) {
            readers.each(IntStream.range(0, 30).boxed().toList(), (lane, i) -> {
                assertThat(busy.add(lane.connection())).as("connection in use").isTrue();
                used.add(lane.connection());
                most.accumulateAndGet(busy.size(), Math::max);
                pause(3);
                busy.remove(lane.connection());
                return i;
            });
            assertThat(readers.connections()).isEqualTo(used.size());
        }
        assertThat(most.get()).isBetween(2, 3);
        assertThat(used).hasSizeBetween(2, 3).contains(first);
        assertThat(source.handedOut).hasSize(used.size() - 1).allMatch(ReadersTest::closed);
        assertThat(first.isClosed()).isFalse();
    }

    @Test
    void theFirstFailureIsThrownOnceEveryPartIsDone() throws SQLException {
        Set<Integer> running = ConcurrentHashMap.newKeySet();
        try (Readers readers = new Readers(first, first.getMetaData(), source, 4)) {
            assertThatThrownBy(() -> readers.each(IntStream.range(0, 20).boxed().toList(), (lane, i) -> {
                running.add(i);
                pause(5);
                running.remove(i);
                if (i == 2) {
                    throw new SQLException("part " + i);
                }
                return i;
            })).isInstanceOf(SQLException.class).hasMessage("part 2");
            assertThat(running).as("parts still running").isEmpty();
            // the readers read on after a failure
            assertThat(readers.each(List.of(1, 2, 3), (lane, i) -> i)).containsExactly(1, 2, 3);
        }
        assertThat(source.handedOut).allMatch(ReadersTest::closed);
    }

    @Test
    void withoutSourceThePartsAreReadOnThisThread() throws SQLException {
        Thread caller = Thread.currentThread();
        try (Readers readers = new Readers(first, first.getMetaData(), null, 8)) {
            assertThat(readers.each(List.of(1, 2, 3), (lane, i) -> {
                assertThat(Thread.currentThread()).isSameAs(caller);
                assertThat(lane.connection()).isSameAs(first);
                return i;
            })).containsExactly(1, 2, 3);
        }
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean closed(Connection c) {
        try {
            return c.isClosed();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Connections to the test database; notes those it hands out. */
    private static final class Source implements DataSource {

        private final List<Connection> handedOut = new CopyOnWriteArrayList<>();

        @Override
        public Connection getConnection() throws SQLException {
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

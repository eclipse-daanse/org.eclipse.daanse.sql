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

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The connections one reading reads on: the one it is given, and up to {@code parallelism - 1} more
 * of a source, opened when a step first needs them. A connection is read on by one thread at a time.
 * {@link #each} reads the parts of a step on all of them and gives their results in the order of the
 * parts; when it returns, no part reads any more, so the caller may use its connection again.
 */
final class Readers implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(Readers.class);

    private static final AtomicInteger THREADS = new AtomicInteger();

    /** A connection to read on, with its metadata. */
    record Lane(Connection connection, DatabaseMetaData metaData) {
    }

    /** Reads one part of a step on {@code lane}. */
    @FunctionalInterface
    interface Part<I, T> {
        T read(Lane lane, I item) throws SQLException;
    }

    private final Lane first;
    private final DataSource further;
    private final int parallelism;
    private final BlockingQueue<Lane> idle = new LinkedBlockingQueue<>();
    private final List<Connection> opened = new ArrayList<>();
    private int lanes = 1;
    private boolean exhausted;
    private ExecutorService threads;

    /**
     * @param further     where the further connections come from; {@code null}: none, the reading is
     *                    one after another on {@code connection}
     * @param parallelism how many connections are read on at most
     */
    Readers(Connection connection, DatabaseMetaData metaData, DataSource further, int parallelism) {
        if (parallelism < 1) {
            throw new IllegalArgumentException("parallelism " + parallelism + " is less than 1");
        }
        this.first = new Lane(connection, metaData);
        this.further = further;
        this.parallelism = further == null ? 1 : parallelism;
        idle.add(first);
    }

    /** Reads on the connection of {@code metaData} alone. */
    static Readers one(DatabaseMetaData metaData) throws SQLException {
        return new Readers(metaData.getConnection(), metaData, null, 1);
    }

    /** The connection the reading was given. */
    Lane first() {
        return first;
    }

    /** How many connections have been read on so far. */
    synchronized int connections() {
        return 1 + opened.size();
    }

    /**
     * {@code part} for each of {@code items}, the results in their order. With one connection the parts
     * are read one after another on this thread. Where a part fails, the parts not yet begun are not
     * read, the running ones are waited for, and the failure of the first part that failed is thrown,
     * those of the others suppressed in it.
     */
    <I, T> List<T> each(List<I> items, Part<I, T> part) throws SQLException {
        if (parallelism == 1 || items.size() < 2) {
            List<T> results = new ArrayList<>(items.size());
            for (I item : items) {
                results.add(part.read(first, item));
            }
            return results;
        }
        if (threads == null) {
            threads = Executors.newFixedThreadPool(parallelism, Readers::thread);
        }
        AtomicBoolean failed = new AtomicBoolean();
        List<Future<T>> parts = new ArrayList<>(items.size());
        for (I item : items) {
            parts.add(threads.submit(() -> {
                if (failed.get()) {
                    return null;
                }
                Lane lane = take();
                try {
                    return part.read(lane, item);
                } catch (Throwable t) {
                    failed.set(true);
                    throw t;
                } finally {
                    idle.add(lane);
                }
            }));
        }
        return join(parts, failed);
    }

    /** The results of {@code parts} in their order, once all are done. */
    private static <T> List<T> join(List<Future<T>> parts, AtomicBoolean failed) throws SQLException {
        List<T> results = new ArrayList<>(parts.size());
        Throwable failure = null;
        boolean interrupted = false;
        for (Future<T> part : parts) {
            while (true) {
                try {
                    results.add(part.get());
                    break;
                } catch (ExecutionException e) {
                    if (failure == null) {
                        failure = e.getCause();
                    } else if (failure != e.getCause()) {
                        failure.addSuppressed(e.getCause());
                    }
                    break;
                } catch (InterruptedException e) {
                    // A part still running reads on a connection the caller may close: stop the parts
                    // not yet begun and wait for the others.
                    interrupted = true;
                    failed.set(true);
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
            if (failure == null) {
                failure = new SQLException("the reading was interrupted");
            }
        }
        if (failure == null) {
            return results;
        }
        if (failure instanceof SQLException e) {
            throw e;
        }
        if (failure instanceof RuntimeException e) {
            throw e;
        }
        if (failure instanceof Error e) {
            throw e;
        }
        throw new SQLException(failure.getMessage(), failure);
    }

    /**
     * An idle connection, a further one where none is idle and the source may give one more, else the
     * next to fall idle.
     */
    private Lane take() throws InterruptedException {
        Lane lane = idle.poll();
        if (lane != null) {
            return lane;
        }
        if (reserve()) {
            Connection connection = null;
            try {
                connection = further.getConnection();
                if (connection == null) {
                    throw new SQLException("the source gave no connection");
                }
                Lane fresh = new Lane(connection, connection.getMetaData());
                keep(connection);
                return fresh;
            } catch (SQLException | RuntimeException e) {
                close(connection);
                giveUp(e);
            }
        }
        return idle.take();
    }

    private synchronized boolean reserve() {
        if (exhausted || lanes >= parallelism) {
            return false;
        }
        lanes++;
        return true;
    }

    private synchronized void keep(Connection connection) {
        opened.add(connection);
    }

    /** The source gives no further connection: the reading goes on with those it has. */
    private synchronized void giveUp(Exception e) {
        lanes--;
        if (!exhausted) {
            exhausted = true;
            LOGGER.warn("A further connection is not opened, the reading goes on with {} of {}: {}", lanes,
                    parallelism, e.getMessage());
        }
    }

    /** Waits for the threads to end and closes the further connections. */
    @Override
    public void close() {
        if (threads != null) {
            threads.shutdown();
            boolean interrupted = false;
            while (true) {
                try {
                    if (threads.awaitTermination(1, TimeUnit.MINUTES)) {
                        break;
                    }
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        List<Connection> toClose;
        synchronized (this) {
            toClose = List.copyOf(opened);
            opened.clear();
        }
        toClose.forEach(Readers::close);
    }

    private static void close(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (SQLException e) {
            LOGGER.warn("A further connection is not closed: {} (SQLState {})", e.getMessage(), e.getSQLState());
        }
    }

    private static Thread thread(Runnable runnable) {
        Thread thread = new Thread(runnable, "metadata-reader-" + THREADS.incrementAndGet());
        thread.setDaemon(true);
        return thread;
    }
}

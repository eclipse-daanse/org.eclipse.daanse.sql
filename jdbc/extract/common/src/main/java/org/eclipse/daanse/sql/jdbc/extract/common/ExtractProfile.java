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

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Properties;

import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead;

/**
 * Every setting of an extract in one place, each with a default measured against two databases. A profile is made
 * once, by {@link #recommended(int, int, int)} or by a bench against the system, kept as a properties file
 * ({@link #save}, {@link #load}) and given to production runs, which no longer measure. The options of the moment,
 * of the parallel read and of the planner are derived from it.
 *
 * @param connections        the connections that read at the same time. Measured best: about one and a half times the
 *                           server's cores, but not more than three times the client's cores; beyond the server the
 *                           server's CPU is the limit, beyond the client its CPU (28 against 28 cores: 42; 30 against
 *                           42: 64; 16 against 42: 48). Change it after a bench, or when the database must keep cores
 *                           for other work
 * @param partsPerConnection the parts a table is cut into per connection. Measured: one to four make no difference;
 *                           more than one evens out a slow part at the end. Change it only for very uneven tables
 * @param fetchSize          the rows per round trip. Measured: large for few connections, small for many (50 000
 *                           below 16 connections, 10 000 up to 32, 2 000 above), because many connections with large
 *                           fetches wait on each other's network turns
 * @param batchSize          the rows handed to a sink at once. Change it when a target writes better in other sizes
 * @param virtualThreads     the reads on virtual threads instead of platform threads. Measured: no gain where the
 *                           client has a core for every two thirds of a connection, a gain where it has fewer (16
 *                           client cores, 48 connections: a fifth more); the recommendation switches them on there
 * @param schedule           how the sources share the connections. Measured: largest first is best on both databases
 * @param queryTimeout       the longest a statement may run, or {@code null} for no limit. Set it for unattended runs
 * @param allowInconsistent  read a database without a fixed moment anyway, each connection as of its own start
 * @param minPartBytes       the smallest part worth a connection's time; a smaller table is read whole
 * @param note               free text: against what and when it was measured, and what it reached
 */
public record ExtractProfile(int connections, int partsPerConnection, int fetchSize, int batchSize,
        boolean virtualThreads, Schedule schedule, Duration queryTimeout, boolean allowInconsistent, long minPartBytes,
        String note) {

    /** How several sources share the connections of one moment. */
    public enum Schedule {
        /** One source after the other, each planned alone and read with all connections. */
        SEQUENTIAL,
        /** All parts in one queue, source after source, in the order given. */
        SHARED,
        /** All parts in one queue, the parts of the sources in turn. */
        INTERLEAVED,
        /** All parts in one queue, the largest source first by its estimate; as given where none is known. */
        LARGEST_FIRST
    }

    private static final int DEFAULT_PARTS_PER_CONNECTION = 2;
    private static final int DEFAULT_BATCH_SIZE = 10_000;
    private static final long DEFAULT_MIN_PART_BYTES = 16L << 20;

    /** Checks the components. */
    public ExtractProfile {
        if (connections < 1 || partsPerConnection < 1 || fetchSize < 1 || batchSize < 1 || minPartBytes < 1) {
            throw new IllegalArgumentException(
                    "connections, parts per connection, fetch size, batch size and part size must be at least 1");
        }
        if (queryTimeout != null && (queryTimeout.isNegative() || queryTimeout.isZero())) {
            throw new IllegalArgumentException("a query timeout must be positive");
        }
        if (schedule == null) {
            schedule = Schedule.LARGEST_FIRST;
        }
        if (note == null) {
            note = "";
        }
    }

    /**
     * The measured rule for a client and a database server: one and a half times the server's cores, at most three
     * times the client's cores and at most {@code maxConnections}; virtual threads where the connections exceed one
     * and a half times the client's cores; the fetch size by the number of connections; every other setting at its
     * default.
     *
     * @param clientCores    the cores of the machine that reads
     * @param serverCores    the cores of the database server
     * @param maxConnections the most connections the database may be given
     */
    public static ExtractProfile recommended(int clientCores, int serverCores, int maxConnections) {
        if (clientCores < 1 || serverCores < 1 || maxConnections < 1) {
            throw new IllegalArgumentException("cores and connections must be at least 1");
        }
        long byServer = Math.round(1.5 * serverCores);
        long byClient = 3L * clientCores;
        int connections = (int) Math.max(1, Math.min(maxConnections, Math.min(byServer, byClient)));
        boolean virtual = connections > 1.5 * clientCores;
        return new ExtractProfile(connections, DEFAULT_PARTS_PER_CONNECTION, fetchSizeFor(connections),
                DEFAULT_BATCH_SIZE, virtual, Schedule.LARGEST_FIRST, null, false, DEFAULT_MIN_PART_BYTES,
                "recommended for " + clientCores + " client and " + serverCores + " server cores");
    }

    /** The measured fetch size for a number of connections. */
    public static int fetchSizeFor(int connections) {
        return connections < 16 ? 50_000 : connections <= 32 ? 10_000 : 2_000;
    }

    /** A builder from the recommendation for this machine taken as both sides, at most 64 connections. */
    public static Builder builder() {
        int cores = Runtime.getRuntime().availableProcessors();
        return recommended(cores, cores, 64).toBuilder();
    }

    /** A builder that starts from this profile. */
    public Builder toBuilder() {
        return new Builder(this);
    }

    /** The options of the moment: connections, thread kind, time limit, inconsistent reads. */
    public ConsistentRead.Options readOptions() {
        ConsistentRead.Options o = ConsistentRead.Options.parallel(connections);
        if (virtualThreads) {
            o = o.onVirtualThreads();
        }
        if (allowInconsistent) {
            o = o.allowingInconsistent();
        }
        return queryTimeout == null ? o : o.withQueryTimeout(queryTimeout);
    }

    /** The options of the parallel read: parts, fetch and batch size, and whether parts are taken in turn. */
    public ParallelExtract.Options extractOptions() {
        ParallelExtract.Options o = ParallelExtract.Options.parts(connections * partsPerConnection)
                .withFetchSize(fetchSize).withBatchSize(batchSize);
        return schedule == Schedule.INTERLEAVED ? o.interleaved() : o;
    }

    /** What the planner cuts the tables with. */
    public ExtractPlanner.Budget budget() {
        return new ExtractPlanner.Budget(connections, partsPerConnection, minPartBytes);
    }

    /** A profile saved by {@link #save(Path)}; settings missing from the file take their defaults. */
    public static ExtractProfile load(Path file) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        int connections = Integer.parseInt(p.getProperty("connections").trim());
        String timeout = p.getProperty("queryTimeout", "").trim();
        return new ExtractProfile(connections,
                Integer.parseInt(p.getProperty("partsPerConnection", "" + DEFAULT_PARTS_PER_CONNECTION).trim()),
                Integer.parseInt(p.getProperty("fetchSize", "" + fetchSizeFor(connections)).trim()),
                Integer.parseInt(p.getProperty("batchSize", "" + DEFAULT_BATCH_SIZE).trim()),
                Boolean.parseBoolean(p.getProperty("virtualThreads", "false").trim()),
                Schedule.valueOf(p.getProperty("schedule", Schedule.LARGEST_FIRST.name()).trim().toUpperCase(Locale.ROOT)),
                timeout.isEmpty() ? null : Duration.parse(timeout),
                Boolean.parseBoolean(p.getProperty("allowInconsistent", "false").trim()),
                Long.parseLong(p.getProperty("minPartBytes", "" + DEFAULT_MIN_PART_BYTES).trim()),
                p.getProperty("note", ""));
    }

    /** Writes the profile as a properties file. */
    public void save(Path file) throws IOException {
        Properties p = new Properties();
        p.setProperty("connections", Integer.toString(connections));
        p.setProperty("partsPerConnection", Integer.toString(partsPerConnection));
        p.setProperty("fetchSize", Integer.toString(fetchSize));
        p.setProperty("batchSize", Integer.toString(batchSize));
        p.setProperty("virtualThreads", Boolean.toString(virtualThreads));
        p.setProperty("schedule", schedule.name());
        p.setProperty("queryTimeout", queryTimeout == null ? "" : queryTimeout.toString());
        p.setProperty("allowInconsistent", Boolean.toString(allowInconsistent));
        p.setProperty("minPartBytes", Long.toString(minPartBytes));
        p.setProperty("note", note);
        try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            p.store(w, "Extract profile: fixed settings for production reads");
        }
    }

    /**
     * Changes one setting at a time. A fetch size not set explicitly follows the connections by the measured rule.
     */
    public static final class Builder {

        private int connections;
        private int partsPerConnection;
        private Integer fetchSize;
        private int batchSize;
        private boolean virtualThreads;
        private Schedule schedule;
        private Duration queryTimeout;
        private boolean allowInconsistent;
        private long minPartBytes;
        private String note;

        private Builder(ExtractProfile from) {
            connections = from.connections;
            partsPerConnection = from.partsPerConnection;
            fetchSize = from.fetchSize == fetchSizeFor(from.connections) ? null : from.fetchSize;
            batchSize = from.batchSize;
            virtualThreads = from.virtualThreads;
            schedule = from.schedule;
            queryTimeout = from.queryTimeout;
            allowInconsistent = from.allowInconsistent;
            minPartBytes = from.minPartBytes;
            note = from.note;
        }

        /** Sets {@link ExtractProfile#connections()}. */
        public Builder connections(int connections) {
            this.connections = connections;
            return this;
        }

        /** Sets {@link ExtractProfile#partsPerConnection()}. */
        public Builder partsPerConnection(int parts) {
            this.partsPerConnection = parts;
            return this;
        }

        /** Sets {@link ExtractProfile#fetchSize()}. */
        public Builder fetchSize(int rows) {
            this.fetchSize = rows;
            return this;
        }

        /** Sets {@link ExtractProfile#batchSize()}. */
        public Builder batchSize(int rows) {
            this.batchSize = rows;
            return this;
        }

        /** Sets {@link ExtractProfile#virtualThreads()}. */
        public Builder virtualThreads(boolean virtual) {
            this.virtualThreads = virtual;
            return this;
        }

        /** Sets {@link ExtractProfile#schedule()}. */
        public Builder schedule(Schedule schedule) {
            this.schedule = schedule;
            return this;
        }

        /** Sets {@link ExtractProfile#queryTimeout()}. */
        public Builder queryTimeout(Duration timeout) {
            this.queryTimeout = timeout;
            return this;
        }

        /** Sets {@link ExtractProfile#allowInconsistent()}. */
        public Builder allowInconsistent(boolean allow) {
            this.allowInconsistent = allow;
            return this;
        }

        /** Sets {@link ExtractProfile#minPartBytes()}. */
        public Builder minPartBytes(long bytes) {
            this.minPartBytes = bytes;
            return this;
        }

        /** Sets {@link ExtractProfile#note()}. */
        public Builder note(String note) {
            this.note = note;
            return this;
        }

        /** The values set so far. */
        public ExtractProfile build() {
            return new ExtractProfile(connections, partsPerConnection,
                    fetchSize != null ? fetchSize : fetchSizeFor(connections), batchSize, virtualThreads, schedule,
                    queryTimeout, allowInconsistent, minPartBytes, note);
        }
    }
}

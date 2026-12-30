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

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import org.eclipse.daanse.sql.dialect.api.Dialect;
import org.eclipse.daanse.sql.dialect.api.generator.ReadSplitGenerator;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead.Outcome;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead.Read;
import org.eclipse.daanse.sql.model.schema.TableReference;

/**
 * Reads the whole result of several sources on the moment of a {@link ConsistentRead}, each {@link TableRead} cut into
 * parts where it can be, and hands the rows of every part in batches to a sink of its own.
 *
 * <p>
 * A table is cut by the storage ranges of its dialect ({@link ReadSplitGenerator}); where the database has none, or
 * the table has no storage of its own (a view), by ranges of its key column when it names one; otherwise it is read
 * whole. A {@link StatementRead} is always read whole. Every part of every source is read on the same moment, and all
 * share the connections of the read. Where the statements name the moment ({@link ConsistentRead#tableAt(String)}),
 * every table statement names it, and a source that cannot sends the whole read to one connection. The statements of the tables are written here, every name quoted by the
 * dialect, so names in mixed case and with special characters are read as they are stored.
 *
 * <p>
 * Each part hands its rows to a {@link BatchSink} of its own; a part that fails aborts its sink, so a sink never
 * stays open. Every statement is made by {@link ConsistentRead#statement(java.sql.Connection)}, so an interrupt, a
 * {@code close()} of the read or its time limit ends the run.
 */
public final class ParallelExtract {

    /** How a source was cut into parts. */
    public enum Split {
        /** By the storage ranges of the database. */
        RANGES,
        /** By ranges of a whole-number key column. */
        KEY,
        /** Not cut: one part. */
        WHOLE
    }

    /**
     * @param parts      the parts a table is cut into where it names none; more parts than connections even out slow
     *                   parts
     * @param fetchSize  the rows the driver fetches at once
     * @param batchSize  the rows handed to a sink at once
     * @param interleave whether the parts of the sources are taken in turn (first part of each source, then the second
     *                   of each, ...) instead of source after source
     */
    public record Options(int parts, int fetchSize, int batchSize, boolean interleave) {

        /** Checks the components. */
        public Options {
            if (parts < 1 || fetchSize < 1 || batchSize < 1) {
                throw new IllegalArgumentException("parts, fetch size and batch size must be at least 1");
            }
        }

        /** {@code parts} parts, 10 000 rows per fetch and per batch, sources one after the other. */
        public static Options parts(int parts) {
            return new Options(parts, 10_000, 10_000, false);
        }

        /** The same options with another fetch size. */
        public Options withFetchSize(int fetchSize) {
            return new Options(parts, fetchSize, batchSize, interleave);
        }

        /** The same options with another batch size. */
        public Options withBatchSize(int batchSize) {
            return new Options(parts, fetchSize, batchSize, interleave);
        }

        /** The same options, the parts of the sources taken in turn. */
        public Options interleaved() {
            return new Options(parts, fetchSize, batchSize, true);
        }
    }

    /**
     * What a source gave.
     *
     * @param split how it was cut
     * @param time  the longest time one of its parts took
     */
    public record Report(String name, Split split, int parts, long rows, Duration time, Throwable failure) {

        /** Whether it ended without a failure. */
        public boolean succeeded() {
            return failure == null;
        }
    }

    private record Part(String source, int index, String sql) {
    }

    private ParallelExtract() {
    }

        /**
     * Reads {@code sources} on the moment of {@code read} into {@code sinks} and reports each source in the order
     * given. Planning and reading share the connections: a table that needs its ranges or key bounds is planned as
     * one read, and its parts join the queue as soon as its plan is known, so the other sources are read meanwhile.
     * With {@link Options#interleave()} every source is planned first, as the parts are then taken in turn.
     */
    public static List<Report> run(ConsistentRead read, Dialect dialect, List<? extends Source> sources,
            Options options, Sinks sinks) throws InterruptedException, SQLException {
        boolean oneConnection = placeOnTheMoment(read, dialect, sources).isPresent();
        Options planOptions = oneConnection ? Options.parts(1).withFetchSize(options.fetchSize())
                .withBatchSize(options.batchSize()) : options;
        List<Plan> plans = new ArrayList<>();
        for (Source source : sources) {
            plans.add(prepare(read, dialect, source, planOptions));
        }
        ConsistentRead.Reads<Long> work = new ConsistentRead.Reads<>();
        if (options.interleave()) {
            planAll(read, dialect, plans, planOptions);
            for (int round = 0, added = -1; added != 0; round++) {
                added = 0;
                for (Plan p : plans) {
                    if (round < p.sqls.size()) {
                        addPart(work, read, dialect, p, round, options, sinks);
                        added++;
                    }
                }
            }
        } else {
            // a source's plan and parts rank by its place: the parts of an earlier source are taken first once known
            for (int rank = 0; rank < plans.size(); rank++) {
                Plan p = plans.get(rank);
                p.rank = rank;
                if (p.size == null) {
                    addParts(work, read, dialect, p, options, sinks);
                    continue;
                }
                Object[] found = new Object[1];
                work.add(new Read<>(p.source.name() + "#plan", c -> {
                    found[0] = p.size.reader().read(c);
                    return 0L;
                }), rank, o -> {
                    settle(read, dialect, p, new Outcome<>(o.name(), found[0], o.failure(), o.time()), planOptions);
                    addParts(work, read, dialect, p, options, sinks);
                });
            }
        }
        List<Outcome<Long>> ran = read.run(work);
        List<Report> reports = new ArrayList<>();
        for (Plan p : plans) {
            long rows = 0;
            Duration longest = Duration.ZERO;
            Throwable failure = p.failure;
            List<Integer> indexes;
            synchronized (p.parts) {
                indexes = new ArrayList<>(p.parts);
            }
            for (int at : indexes) {
                Outcome<Long> o = ran.get(at);
                if (o.succeeded()) {
                    rows += o.value();
                } else if (failure == null) {
                    failure = o.failure();
                } else {
                    failure.addSuppressed(o.failure());
                }
                if (o.time().compareTo(longest) > 0) {
                    longest = o.time();
                }
            }
            reports.add(new Report(p.source.name(), p.split, p.sqls.size(), rows, longest, failure));
        }
        return reports;
    }

    /** Adds the parts of {@code p} to {@code work}, in their order. */
    private static void addParts(ConsistentRead.Reads<Long> work, ConsistentRead read, Dialect dialect, Plan p,
            Options options, Sinks sinks) {
        for (int i = 0; i < p.sqls.size(); i++) {
            addPart(work, read, dialect, p, i, options, sinks);
        }
    }

    private static void addPart(ConsistentRead.Reads<Long> work, ConsistentRead read, Dialect dialect, Plan p, int i,
            Options options, Sinks sinks) {
        Part part = new Part(p.source.name(), i, p.sqls.get(i));
        p.parts.add(work.add(new Read<>(part.source() + "#" + part.index(),
                c -> readPart(read, c, dialect.readSplitGenerator(), part, options, sinks)), p.rank, null));
    }

    /**
     * Puts the sources on the moment of {@code read} where its statements name the moment
     * ({@link ConsistentRead#momentInStatements()}): each table is tried once as of the moment. When a source is a
     * statement, not a table, or a table refuses the moment (a missing right, a definition younger than the moment),
     * the read changes to one connection ({@link ConsistentRead#toOneConnection()}), which holds every source on one
     * moment. A table that cannot be read at all does not count: its read fails later on any moment. Elsewhere this
     * does nothing.
     *
     * @return why the read changed to one connection, or empty where it did not
     * @throws SQLException when the read changes to one connection and its first connection is lost
     */
    public static Optional<String> placeOnTheMoment(ConsistentRead read, Dialect dialect, List<? extends Source> sources)
            throws InterruptedException, SQLException {
        if (!read.momentInStatements()) {
            return Optional.empty();
        }
        List<String> why = new ArrayList<>();
        List<Read<String>> tries = new ArrayList<>();
        for (Source source : sources) {
            if (source instanceof StatementRead s) {
                why.add(s.name() + " is a statement, not a table");
            } else {
                TableRead t = (TableRead) source;
                tries.add(new Read<>(t.name(), c -> refusal(read, c, dialect, t)));
            }
        }
        if (why.isEmpty()) {
            for (Outcome<String> o : read.run(tries)) {
                if (!o.succeeded()) {
                    why.add(o.name() + ": " + firstLine(o.failure().getMessage()));
                } else if (o.value() != null) {
                    why.add(o.name() + ": " + o.value());
                }
            }
        }
        if (why.isEmpty()) {
            return Optional.empty();
        }
        read.toOneConnection();
        return Optional.of(String.join("; ", why));
    }

    /** Why the table refuses the moment, or {@code null} where it takes it or cannot be read at all. */
    private static String refusal(ConsistentRead read, Connection c, Dialect dialect, TableRead t) throws SQLException {
        try (Statement s = read.statement(c);
                ResultSet rs = s.executeQuery("SELECT 1 FROM " + from(read, dialect, t) + " WHERE 1 = 0")) {
            return null;
        } catch (SQLException atMoment) {
            try (Statement s = read.statement(c);
                    ResultSet rs = s.executeQuery("SELECT 1 FROM " + quoted(dialect, t) + " " + ALIAS + " WHERE 1 = 0")) {
                return firstLine(atMoment.getMessage());
            } catch (SQLException plain) {
                return null;
            }
        }
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "no message";
        }
        int end = message.indexOf('\n');
        return (end < 0 ? message : message.substring(0, end)).strip();
    }

    /**
     * Reads one part into its sink, on a statement the dialect prepared for a large read; a failure of the read or of
     * the sink aborts the sink and is thrown.
     */
    private static long readPart(ConsistentRead read, Connection c, ReadSplitGenerator splits, Part part,
            Options options, Sinks sinks) throws Exception {
        try (Statement s = read.statement(c)) {
            s.setFetchSize(options.fetchSize());
            splits.prepareRead(s, part.sql());
            try (ResultSet rs = s.executeQuery(part.sql())) {
                Columns columns = Columns.of(rs.getMetaData());
                ColumnReader[] readers = ColumnReader.of(columns, splits.longOverflowThrows());
                BatchSink sink = sinks.open(part.source(), part.index(), columns);
                try {
                    ColumnBatch batch = new ColumnBatch(columns, options.batchSize());
                    long n = 0;
                    while (rs.next()) {
                        int row = batch.rows();
                        for (int k = 0; k < readers.length; k++) {
                            readers[k].read(rs, k + 1, batch, k, row);
                        }
                        batch.added();
                        n++;
                        if (batch.full()) {
                            sink.accept(batch);
                            batch = new ColumnBatch(columns, options.batchSize());
                            if (Thread.currentThread().isInterrupted()) {
                                // a cancel reaches only a statement the server runs, not one the client fetches from
                                throw new InterruptedException("the read was ended");
                            }
                        }
                    }
                    if (batch.rows() > 0) {
                        sink.accept(batch);
                    }
                    sink.end();
                    return n;
                } catch (Throwable failure) {
                    try {
                        sink.abort(failure);
                    } catch (RuntimeException | Error e) {
                        failure.addSuppressed(e);
                    }
                    throw failure;
                }
            }
        }
    }

    private static final class Plan {
        final Source source;
        volatile Split split = Split.WHOLE;
        volatile List<String> sqls;
        volatile Throwable failure;
        /** The read that finds the bounds to cut by, or {@code null} where nothing needs reading. */
        Read<Object> size;
        /** The rank of its reads: its place among the sources. */
        int rank;
        /** Where the outcomes of the parts stand among the reads of the run. */
        final List<Integer> parts = Collections.synchronizedList(new ArrayList<>());

        Plan(Source source, String whole) {
            this.source = source;
            this.sqls = List.of(whole);
        }
    }

    /** The alias every statement of a table gives it; a filter may name the table by it. */
    static final String ALIAS = "t";

    /**
     * How {@code source} is cut where nothing needs reading: a statement and a table of one part whole; a table to cut
     * gets the read that finds its bounds ({@link Plan#size}), to be settled by {@link #settle}.
     */
    private static Plan prepare(ConsistentRead read, Dialect dialect, Source source, Options options) {
        if (source instanceof StatementRead s) {
            return new Plan(s, s.sql());
        }
        ReadSplitGenerator splits = dialect.readSplitGenerator();
        TableRead t = (TableRead) source;
        Plan p = new Plan(t, select(read, dialect, t, null));
        int wanted = t.parts() > 0 ? t.parts() : options.parts();
        if (wanted < 2) {
            return p;
        }
        List<String> ranges = splits.rangesQueries(t.table(), wanted, t.rows());
        String keyBounds = t.keyColumn() == null ? null
                : "SELECT MIN(" + key(dialect, t) + "), MAX(" + key(dialect, t) + ") FROM " + from(read, dialect, t)
                        + where(t.filter(), null);
        if (!ranges.isEmpty()) {
            p.split = Split.RANGES;
            // a table without storage of its own gives no bounds; then its key, if it names one, cuts it
            p.size = new Read<>(t.name(), c -> {
                List<String> bounds = bounds(read, c, ranges);
                return bounds.isEmpty() && keyBounds != null ? numbers(read, c, keyBounds) : bounds;
            });
        } else if (keyBounds != null) {
            p.split = Split.KEY;
            p.size = new Read<>(t.name(), c -> numbers(read, c, keyBounds));
        }
        return p;
    }

    /** Plans every source that needs it, all tables at once, before anything is read. */
    private static void planAll(ConsistentRead read, Dialect dialect, List<Plan> plans, Options options)
            throws InterruptedException {
        List<Plan> sized = new ArrayList<>();
        List<Read<Object>> sizes = new ArrayList<>();
        for (Plan p : plans) {
            if (p.size != null) {
                sized.add(p);
                sizes.add(p.size);
            }
        }
        List<Outcome<Object>> found = read.run(sizes);
        for (int i = 0; i < sized.size(); i++) {
            settle(read, dialect, sized.get(i), found.get(i), options);
        }
    }

    /** Cuts {@code p} by the bounds its size read found; where they cannot be read, the table is read whole. */
    private static void settle(ConsistentRead read, Dialect dialect, Plan p, Outcome<Object> o, Options options) {
        TableRead t = (TableRead) p.source;
        if (!o.succeeded()) {
            if (p.split == Split.RANGES) {
                // the ranges need rights on the storage that a reader may lack: the table is read whole
                p.split = Split.WHOLE;
                return;
            }
            p.failure = o.failure();
            p.sqls = List.of();
            return;
        }
        int wanted = t.parts() > 0 ? t.parts() : options.parts();
        if (o.value() instanceof long[] keys) {
            p.sqls = byKey(read, dialect, t, keys, wanted);
            p.split = p.sqls.size() > 1 ? Split.KEY : Split.WHOLE;
        } else {
            @SuppressWarnings("unchecked")
            List<String> bounds = (List<String>) o.value();
            if (bounds.isEmpty()) {
                p.split = Split.WHOLE;
            } else {
                p.sqls = byRanges(read, dialect, t, dialect.readSplitGenerator(), bounds);
            }
        }
    }

    /** {@code SELECT <columns> FROM <table> t WHERE (<filter>) AND (<range>)}, every name quoted. */
    static String select(ConsistentRead read, Dialect dialect, TableRead t, String range) {
        String columns = t.columns().isEmpty() ? "*"
                : t.columns().stream().map(dialect::quoteIdentifier).collect(Collectors.joining(", "));
        return "SELECT " + columns + " FROM " + from(read, dialect, t) + where(t.filter(), range);
    }

    /** The table as of the moment of the read, with its alias. */
    private static String from(ConsistentRead read, Dialect dialect, TableRead t) {
        return read.tableAt(quoted(dialect, t)) + " " + ALIAS;
    }

    private static String quoted(Dialect dialect, TableRead t) {
        TableReference table = t.table();
        return dialect.quoteIdentifier(table.schema().map(s -> s.name()).orElse(null), table.name());
    }

    private static String key(Dialect dialect, TableRead t) {
        return ALIAS + "." + dialect.quoteIdentifier(t.keyColumn());
    }

    private static String where(String filter, String range) {
        if (filter == null && range == null) {
            return "";
        }
        if (filter == null || range == null) {
            return " WHERE (" + (filter == null ? range : filter) + ")";
        }
        return " WHERE (" + filter + ") AND (" + range + ")";
    }

    /**
     * The bounds from the first of the queries that runs and gives some; a reader may lack the rights for the better
     * ones, and a sample of a small table may hold no row.
     */
    private static List<String> bounds(ConsistentRead read, Connection c, List<String> queries) throws Exception {
        SQLException last = null;
        List<String> found = null;
        for (String query : queries) {
            List<String> bounds = new ArrayList<>();
            try (Statement s = read.statement(c); ResultSet rs = s.executeQuery(query)) {
                while (rs.next()) {
                    bounds.add(rs.getString(1));
                }
                if (!bounds.isEmpty()) {
                    return bounds;
                }
                found = bounds;
            } catch (SQLException e) {
                if (last != null) {
                    e.addSuppressed(last);
                }
                last = e;
            }
        }
        if (found != null) {
            return found;
        }
        throw last;
    }

    private static List<String> byRanges(ConsistentRead read, Dialect dialect, TableRead t, ReadSplitGenerator splits,
            List<String> bounds) {
        List<String> sqls = new ArrayList<>(bounds.size() + 1);
        for (int i = 0; i <= bounds.size(); i++) {
            String lower = i == 0 ? null : bounds.get(i - 1);
            String upper = i == bounds.size() ? null : bounds.get(i);
            sqls.add(select(read, dialect, t, splits.range(ALIAS, lower, upper).orElseThrow()));
        }
        return sqls;
    }

    private static long[] numbers(ConsistentRead read, Connection c, String query) throws Exception {
        try (Statement s = read.statement(c); ResultSet rs = s.executeQuery(query)) {
            if (!rs.next()) {
                throw new IllegalStateException("no row: " + query);
            }
            int n = rs.getMetaData().getColumnCount();
            long[] values = new long[n];
            for (int i = 0; i < n; i++) {
                long v = rs.getLong(i + 1);
                values[i] = rs.wasNull() ? Long.MIN_VALUE : v;
            }
            return values;
        }
    }

    /** Ranges of the key; the first range also takes the rows whose key is null. */
    private static List<String> byKey(ConsistentRead read, Dialect dialect, TableRead t, long[] bounds, int parts) {
        if (bounds[0] == Long.MIN_VALUE) {
            return List.of(select(read, dialect, t, null));
        }
        String column = key(dialect, t);
        long min = bounds[0], max = bounds[1];
        long width = max - min + 1;
        int n = (int) Math.max(1, Math.min(parts, width));
        long step = (width + n - 1) / n;
        List<String> sqls = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            long lo = min + i * step, hi = lo + step - 1;
            if (n == 1) {
                sqls.add(select(read, dialect, t, null));
                break;
            }
            String range = i == 0 ? column + " <= " + hi + " OR " + column + " IS NULL"
                    : i == n - 1 ? column + " >= " + lo : column + " BETWEEN " + lo + " AND " + hi;
            sqls.add(select(read, dialect, t, range));
        }
        return sqls;
    }
}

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

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.api.generator.ConsistentReadGenerator;
import org.eclipse.daanse.sql.dialect.api.generator.ConsistentReadGenerator.Sharing;

/**
 * Reads that see a database as of one moment. {@link #open} fixes the moment on a first connection; where the
 * database lets further connections join it, up to {@link Options#parallelism()} connections read in parallel,
 * otherwise the reads run one after the other on the first. {@link #close()} ends every transaction; nothing is
 * written.
 *
 * <p>
 * On a database whose statements name the moment themselves ({@link Sharing#STATEMENTS}) every connection reads it
 * without joining; a read puts a table on it with {@link #tableAt(String)}. Where a source cannot name it,
 * {@link #toOneConnection()} gives up the parallel reads: every read then runs on the first connection, whose
 * transaction has held one moment since {@link #open}.
 *
 * <p>
 * A read that fails with an {@link SQLException} leaves its transaction unusable on most databases. The connection
 * then leaves the read; on a joined connection a fresh transaction joins the moment again, while the first
 * connection, which holds the moment itself, stays out. Reads that no connection can take any more are reported as
 * failed. A read that fails in its own code, not in the database, keeps its connection. Where the first connection
 * cannot join again (its transaction is the moment, as on PostgreSQL), each of its reads runs under a savepoint, so
 * that a failed read ends only itself and the moment stays for the others to join.
 *
 * <p>
 * A read that makes its statements with {@link #statement(Connection)} can be ended from outside: an interrupt of
 * the thread in {@link #run} and {@link #close()} cancel every running statement, and
 * {@link Options#queryTimeout()} ends a statement that runs too long.
 */
public final class ConsistentRead implements AutoCloseable {

    /**
     * How a read is opened; start with {@link #parallel(int)} and change one setting at a time.
     *
     * @param parallelism       the most connections that read at the same time
     * @param allowInconsistent on a database without a fixed moment, read anyway, each connection as of its own
     *                          start; otherwise {@link #open} refuses
     * @param virtualThreads    the reads run on virtual threads instead of platform threads, one per connection.
     *                          Measured: no gain at the best number of connections, a loss below it, a gain only
     *                          above it; platform threads stay the default
     * @param queryTimeout      the longest a statement made by {@link ConsistentRead#statement(Connection)} may run,
     *                          or {@code null} for no limit; the driver counts it in whole seconds
     */
    public record Options(int parallelism, boolean allowInconsistent, boolean virtualThreads, Duration queryTimeout) {

        /** Checks the components. */
        public Options {
            if (parallelism < 1) {
                throw new IllegalArgumentException("parallelism must be at least 1");
            }
            if (queryTimeout != null && (queryTimeout.isNegative() || queryTimeout.isZero())) {
                throw new IllegalArgumentException("a query timeout must be positive");
            }
        }

        /** Up to {@code parallelism} connections, a fixed moment required, platform threads, no time limit. */
        public static Options parallel(int parallelism) {
            return new Options(parallelism, false, false, null);
        }

        /** The same options, reading even where the database has no fixed moment. */
        public Options allowingInconsistent() {
            return new Options(parallelism, true, virtualThreads, queryTimeout);
        }

        /** The same options, the reads on virtual threads. */
        public Options onVirtualThreads() {
            return new Options(parallelism, allowInconsistent, true, queryTimeout);
        }

        /** The same options, every statement ended after {@code timeout}. */
        public Options withQueryTimeout(Duration timeout) {
            return new Options(parallelism, allowInconsistent, virtualThreads, timeout);
        }
    }

    /** One read: a name for its result, and what it does on a connection that sees the moment. */
    public record Read<R>(String name, Reader<R> reader) {

        /** Checks the components. */
        public Read {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(reader, "reader");
        }
    }

    /** What a read does on a connection that sees the moment. */
    @FunctionalInterface
    public interface Reader<R> {
        /** Reads on {@code connection}, which sees the moment, and gives the value of the read. */
        R read(Connection connection) throws Exception;
    }

    /** What one read gave: its value, or why it failed, and how long it took. */
    public record Outcome<R>(String name, R value, Throwable failure, Duration time) {

        /** Whether it ended without a failure. */
        public boolean succeeded() {
            return failure == null;
        }
    }

    private final ConsistentReadGenerator generator;
    private Sharing sharing;
    private final boolean consistent;
    private String moment;
    private List<Connection> connections;
    private final boolean virtualThreads;
    private final Duration queryTimeout;
    private final boolean savepoints;
    /** The statement each connection runs or ran last; cancelled from outside. */
    private final AtomicReferenceArray<Statement> running;
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile ExecutorService current;

    /** How long an end from outside waits for the reads to give up their connections. */
    private static final Duration END_WAIT = Duration.ofSeconds(60);

    private ConsistentRead(ConsistentReadGenerator generator, Sharing sharing, boolean consistent, String moment,
            List<Connection> connections, Options options) {
        this.generator = generator;
        this.sharing = sharing;
        this.consistent = consistent;
        this.moment = moment;
        this.connections = connections;
        this.virtualThreads = options.virtualThreads();
        this.queryTimeout = options.queryTimeout();
        this.running = new AtomicReferenceArray<>(connections.size());
        this.savepoints = supportsSavepoints(connections.get(0));
    }

    /**
     * Fixes the moment and opens the connections that read it.
     *
     * @throws SQLFeatureNotSupportedException when the database has no fixed moment for a read and
     *                                         {@link Options#allowInconsistent()} is not set
     */
    public static ConsistentRead open(DataSource dataSource, ConsistentReadGenerator generator, Options options)
            throws SQLException {
        Sharing sharing = generator.sharing();
        List<Connection> connections = new ArrayList<>();
        try {
            if (sharing == Sharing.NONE) {
                if (!options.allowInconsistent()) {
                    throw new SQLFeatureNotSupportedException(
                            "the database has no fixed moment for a read; allow an inconsistent read to read anyway");
                }
                for (int i = 0; i < options.parallelism(); i++) {
                    Connection c = dataSource.getConnection();
                    connections.add(c);
                    try {
                        c.setReadOnly(true);
                    } catch (SQLFeatureNotSupportedException e) {
                        // a hint only: the reads write nothing either way
                    }
                    c.setAutoCommit(false);
                }
                return new ConsistentRead(generator, sharing, false, null, connections, options);
            }
            Connection first = dataSource.getConnection();
            connections.add(first);
            first.setAutoCommit(false);
            execute(first, generator.begin());
            String moment = generator.momentQuery().isPresent() ? single(first, generator.momentQuery().get())
                    : null;
            if (sharing == Sharing.CONNECTIONS) {
                if (moment == null) {
                    throw new SQLException("the dialect shares a moment but names none to join");
                }
                if (generator.firstJoins()) {
                    execute(first, generator.join(moment));
                }
                joinAll(dataSource, generator, moment, options.parallelism() - 1, connections);
            } else if (sharing == Sharing.STATEMENTS) {
                if (moment == null) {
                    throw new SQLException("the dialect names the moment in its statements but names none");
                }
                joinAll(dataSource, generator, moment, options.parallelism() - 1, connections);
            }
            return new ConsistentRead(generator, sharing, true, moment, connections, options);
        } catch (SQLException | RuntimeException e) {
            for (Connection c : connections) {
                end(c, e);
            }
            throw e;
        }
    }

    /** Whether every read sees the same moment. */
    public boolean consistent() {
        return consistent;
    }

    /** How the database names the moment, where it names one. */
    public Optional<String> moment() {
        return Optional.ofNullable(moment);
    }

    /** How many connections read. */
    public int connections() {
        return connections.size();
    }

    /**
     * Whether every statement must name the moment itself ({@link #tableAt(String)}): then only reads of tables are
     * on it, until {@link #toOneConnection()}.
     */
    public boolean momentInStatements() {
        return sharing == Sharing.STATEMENTS;
    }

    /**
     * The table {@code table}, as a FROM clause names it, for a read on the moment: as of the moment where the
     * statements name it ({@link #momentInStatements()}), elsewhere the table itself, as the connection holds the
     * moment.
     */
    public String tableAt(String table) {
        return sharing == Sharing.STATEMENTS ? generator.tableAt(table, moment) : table;
    }

    /**
     * Gives up the parallel reads of a database whose statements name the moment: every later read runs on the
     * first connection, in the transaction that has held one moment since {@link #open}, and a table needs no
     * {@link #tableAt(String)} any more. The other connections are closed. For a source that cannot name the moment:
     * a statement that is not a read of one table, or a table that refuses it. Never during a {@link #run}.
     *
     * @throws IllegalStateException when the statements do not name the moment, or during a run
     * @throws SQLException          when the first connection is lost and with it the moment
     */
    public void toOneConnection() throws SQLException {
        if (sharing != Sharing.STATEMENTS) {
            throw new IllegalStateException("only a read whose statements name the moment changes to one connection");
        }
        if (current != null) {
            throw new IllegalStateException("not during a run");
        }
        Connection first = connections.get(0);
        if (first.isClosed()) {
            throw new SQLException("the first connection, and with it the moment, is lost");
        }
        for (int i = connections.size() - 1; i > 0; i--) {
            Connection c = connections.get(i);
            try {
                try {
                    c.rollback();
                } finally {
                    c.close();
                }
            } catch (SQLException e) {
                // a connection given up: whatever it reports, the reads go on without it
            }
        }
        connections = new ArrayList<>(List.of(first));
        sharing = Sharing.ONE_CONNECTION;
        moment = null;
    }

    /**
     * A statement on {@code connection}, which must be one this read handed to a {@link Reader}. It runs with the
     * time limit of the options, and an interrupt of {@link #run} or a {@link #close()} cancels it. The reader closes
     * it as any statement.
     */
    public Statement statement(Connection connection) throws SQLException {
        int worker = -1;
        for (int i = 0; i < connections.size(); i++) {
            if (connections.get(i) == connection) {
                worker = i;
            }
        }
        if (worker < 0) {
            throw new IllegalArgumentException("the connection is not one of this read");
        }
        if (closed.get()) {
            throw new SQLException("the read is closed");
        }
        Statement s = connection.createStatement();
        if (queryTimeout != null) {
            s.setQueryTimeout((int) Math.max(1, (queryTimeout.toMillis() + 999) / 1000));
        }
        running.set(worker, s);
        return s;
    }

    /**
     * Runs the reads, each on one of the connections, and gives their outcomes in the order of {@code reads}. A
     * read that fails does not stop the others. An interrupt cancels the running statements, waits for the reads to
     * give up their connections and throws.
     */
    public <R> List<Outcome<R>> run(List<Read<R>> reads) throws InterruptedException {
        Reads<R> work = new Reads<>();
        for (Read<R> r : reads) {
            work.add(r);
        }
        return run(work);
    }

    /**
     * Runs {@code work} and every read added to it while it runs, each on one of the connections, and gives the
     * outcomes in the order the reads were added. A connection without a read waits while reads still run that may
     * add more, so that a read which finds what to read next keeps the others busy. A read that fails does not stop
     * the others. An interrupt cancels the running statements, waits for the reads to give up their connections and
     * throws.
     */
    public <R> List<Outcome<R>> run(Reads<R> work) throws InterruptedException {
        if (closed.get()) {
            throw new IllegalStateException("the read is closed");
        }
        ExecutorService workers = Executors.newFixedThreadPool(connections.size(), virtualThreads
                ? Thread.ofVirtual().name("consistent-read-", 0).factory()
                : runnable -> {
            Thread t = new Thread(runnable, "consistent-read");
            t.setDaemon(true);
            return t;
        });
        current = workers;
        try {
            List<Future<?>> started = new ArrayList<>();
            for (int w = 0; w < connections.size(); w++) {
                final int worker = w;
                started.add(workers.submit(() -> work(worker, work)));
            }
            for (Future<?> f : started) {
                try {
                    f.get();
                } catch (ExecutionException e) {
                    // a worker reports its failures as outcomes; anything else ends it, and its reads are left
                }
            }
        } catch (InterruptedException e) {
            cancelAll();
            throw e;
        } finally {
            workers.shutdownNow();
            awaitEnd(workers);
            current = null;
        }
        return work.outcomes();
    }

    /**
     * Reads for {@link ConsistentRead#run(Reads)}; a read may add further reads while it runs, and a step after a read
     * sees its outcome and may add reads too. A free connection takes the read of the lowest rank waiting, of equal
     * rank the one added first.
     */
    public static final class Reads<R> {

        private final List<Read<R>> reads = new ArrayList<>();
        private final List<Consumer<Outcome<R>>> afters = new ArrayList<>();
        private final List<Outcome<R>> outcomes = new ArrayList<>();
        /** Rank and place of each waiting read in one number, lowest first. */
        private final PriorityBlockingQueue<Long> waiting = new PriorityBlockingQueue<>();
        /** Reads added and not yet done with their step after; a connection waits for more while it is above 0. */
        private final AtomicInteger pending = new AtomicInteger();

        /** Adds {@code read} of rank 0; gives its place in the outcomes. */
        public int add(Read<R> read) {
            return add(read, 0, null);
        }

        /**
         * Adds {@code read} of rank {@code rank} (0 or more, lower first) and the step that runs after it on the same
         * thread, given its outcome, after a failed read is rolled back on its connection; gives its place in the
         * outcomes.
         */
        public int add(Read<R> read, int rank, Consumer<Outcome<R>> after) {
            Objects.requireNonNull(read, "read");
            if (rank < 0) {
                throw new IllegalArgumentException("rank must not be negative");
            }
            int index;
            synchronized (this) {
                index = reads.size();
                reads.add(read);
                afters.add(after);
                outcomes.add(null);
            }
            pending.incrementAndGet();
            waiting.add(((long) rank << 32) | index);
            return index;
        }

        /** The next read to run, or -1 when none is left and none can be added any more. */
        int next() throws InterruptedException {
            while (true) {
                Long key = waiting.poll();
                if (key != null) {
                    return (int) (key & 0xFFFF_FFFFL);
                }
                if (pending.get() == 0) {
                    return -1;
                }
                LockSupport.parkNanos(500_000);
                if (Thread.interrupted()) {
                    throw new InterruptedException();
                }
            }
        }

        synchronized Read<R> read(int index) {
            return reads.get(index);
        }

        void done(int index, Outcome<R> outcome) {
            Consumer<Outcome<R>> after;
            synchronized (this) {
                outcomes.set(index, outcome);
                after = afters.get(index);
            }
            try {
                if (after != null) {
                    after.accept(outcome);
                }
            } catch (RuntimeException | Error e) {
                // the step after the read failed: its outcome says so, and the run goes on
                synchronized (this) {
                    outcomes.set(index, new Outcome<>(outcome.name(), null, e, outcome.time()));
                }
            } finally {
                pending.decrementAndGet();
            }
        }

        /** The outcomes in the order the reads were added; a read no connection was left for has failed. */
        synchronized List<Outcome<R>> outcomes() {
            List<Outcome<R>> result = new ArrayList<>(outcomes.size());
            for (int i = 0; i < outcomes.size(); i++) {
                Outcome<R> o = outcomes.get(i);
                result.add(o != null ? o
                        : new Outcome<>(reads.get(i).name(), null,
                                new SQLException("no connection was left to read it on the moment"), Duration.ZERO));
            }
            return result;
        }
    }

    private <R> void work(int worker, Reads<R> work) {
        Connection connection = connections.get(worker);
        boolean guarded = savepoints && !rejoinable(worker);
        int next;
        try {
            while (!closed.get() && !Thread.currentThread().isInterrupted() && (next = work.next()) >= 0) {
                Read<R> read = work.read(next);
                long start = System.nanoTime();
                Savepoint savepoint = null;
                try {
                    if (guarded) {
                        savepoint = connection.setSavepoint();
                    }
                    R value = read.reader().read(connection);
                    if (savepoint != null) {
                        release(connection, savepoint);
                    }
                    work.done(next, new Outcome<>(read.name(), value, null, Duration.ofNanos(System.nanoTime() - start)));
                } catch (Exception | AssertionError e) {
                    Outcome<R> failed = new Outcome<>(read.name(), null, e, Duration.ofNanos(System.nanoTime() - start));
                    if (savepoint != null && backTo(connection, savepoint, e)) {
                        // only the read failed: the transaction, and with it the moment, goes on
                        work.done(next, failed);
                        continue;
                    }
                    if (!(e instanceof SQLException) && isOpen(connection)) {
                        // the database did not fail: the transaction still sees the moment
                        work.done(next, failed);
                        continue;
                    }
                    Connection again = rejoin(worker, connection, e);
                    work.done(next, failed);
                    if (again == null) {
                        return;
                    }
                    connection = again;
                } catch (Error e) {
                    // the read is done for the others to see before the worker ends, so that none waits for it
                    work.done(next, new Outcome<>(read.name(), null, e, Duration.ofNanos(System.nanoTime() - start)));
                    throw e;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** A fresh transaction on the moment for a joined connection after a failed read, or {@code null}. */
    private Connection rejoin(int worker, Connection broken, Throwable cause) {
        if (closed.get() || Thread.currentThread().isInterrupted()) {
            return null;
        }
        if (!rejoinable(worker)) {
            return null;
        }
        try {
            broken.rollback();
            if (consistent) {
                execute(broken, generator.end());
                execute(broken, generator.join(moment));
            }
            return broken;
        } catch (SQLException e) {
            cause.addSuppressed(e);
            return null;
        }
    }

    /**
     * Ends every transaction without writing and closes the connections. During a {@link #run} on another thread it
     * first cancels the running statements and waits until the reads have given up their connections. A connection
     * already lost is only closed.
     */
    @Override
    public void close() throws SQLException {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        ExecutorService active = current;
        if (active != null) {
            cancelAll();
            active.shutdownNow();
            awaitEnd(active);
        }
        SQLException first = null;
        // the first connection holds the moment the others joined: it ends last
        for (int i = connections.size() - 1; i >= 0; i--) {
            try {
                Connection c = connections.get(i);
                if (c.isClosed()) {
                    continue;
                }
                try {
                    c.rollback();
                    if (consistent) {
                        execute(c, generator.end());
                    }
                } finally {
                    c.close();
                }
            } catch (SQLException e) {
                if (first == null) {
                    first = e;
                } else {
                    first.addSuppressed(e);
                }
            }
        }
        if (first != null) {
            throw first;
        }
    }

    /**
     * Whether a fresh transaction on this connection can join the moment again. The first connection of a read whose
     * statements name the moment keeps its transaction for {@link #toOneConnection()}.
     */
    private boolean rejoinable(int worker) {
        return !consistent || sharing == Sharing.STATEMENTS && worker > 0
                || sharing == Sharing.CONNECTIONS && (worker > 0 || generator.firstJoins());
    }

    /** Releases a savepoint; one the driver cannot release (Oracle) stays until the transaction ends, at no cost. */
    private static void release(Connection c, Savepoint savepoint) throws SQLException {
        try {
            c.releaseSavepoint(savepoint);
        } catch (SQLFeatureNotSupportedException e) {
            // kept: rolling back to a later savepoint or ending the transaction drops it
        }
    }

    private static boolean backTo(Connection c, Savepoint savepoint, Throwable cause) {
        try {
            c.rollback(savepoint);
            return true;
        } catch (SQLException e) {
            cause.addSuppressed(e);
            return false;
        }
    }

    private static boolean supportsSavepoints(Connection c) {
        try {
            return c.getMetaData().supportsSavepoints();
        } catch (SQLException | RuntimeException e) {
            return false;
        }
    }

    private static boolean isOpen(Connection c) {
        try {
            return !c.isClosed();
        } catch (SQLException e) {
            return false;
        }
    }

    private void cancelAll() {
        for (int i = 0; i < running.length(); i++) {
            Statement s = running.get(i);
            if (s != null) {
                try {
                    s.cancel();
                } catch (SQLException e) {
                    // closed already, or the driver cannot cancel: the read ends on its own
                }
            }
        }
    }

    /**
     * Waits until the workers have ended, at most {@link #END_WAIT}, so that their connections are free; an
     * interrupt meanwhile is kept for the caller.
     */
    private static void awaitEnd(ExecutorService workers) {
        long deadline = System.nanoTime() + END_WAIT.toNanos();
        boolean interrupted = false;
        while (true) {
            try {
                workers.awaitTermination(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Opens {@code count} further connections on the moment at once and adds them to {@code connections}: a database
     * logs a connection on in tens of milliseconds, which one after the other add up before the first row. Where one
     * fails, those that opened are added too, so that the caller ends them all, and the first failure is thrown.
     */
    private static void joinAll(DataSource dataSource, ConsistentReadGenerator generator, String moment, int count,
            List<Connection> connections) throws SQLException {
        if (count <= 0) {
            return;
        }
        List<Future<Connection>> opening = new ArrayList<>(count);
        try (ExecutorService openers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < count; i++) {
                opening.add(openers.submit(() -> joined(dataSource, generator, moment)));
            }
        }
        SQLException failure = null;
        for (Future<Connection> f : opening) {
            try {
                connections.add(f.get());
            } catch (ExecutionException e) {
                SQLException cause = e.getCause() instanceof SQLException sql ? sql
                        : new SQLException("a connection did not join the moment", e.getCause());
                if (failure == null) {
                    failure = cause;
                } else {
                    failure.addSuppressed(cause);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (failure == null) {
                    failure = new SQLException("interrupted while the connections joined the moment", e);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static Connection joined(DataSource dataSource, ConsistentReadGenerator generator, String moment)
            throws SQLException {
        Connection c = dataSource.getConnection();
        try {
            c.setAutoCommit(false);
            execute(c, generator.join(moment));
            return c;
        } catch (SQLException e) {
            end(c, e);
            throw e;
        }
    }

    private static void execute(Connection c, List<String> statements) throws SQLException {
        try (Statement s = c.createStatement()) {
            for (String sql : statements) {
                s.execute(sql);
            }
        }
    }

    private static String single(Connection c, String query) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(query)) {
            if (!rs.next()) {
                throw new SQLException("the moment query gave no row: " + query);
            }
            return rs.getString(1);
        }
    }

    private static void end(Connection c, Exception cause) {
        try {
            try {
                c.rollback();
            } finally {
                c.close();
            }
        } catch (SQLException e) {
            cause.addSuppressed(e);
        }
    }
}

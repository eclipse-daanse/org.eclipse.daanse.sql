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
package org.eclipse.daanse.sql.jdbc.extract.bench;

import java.io.IOException;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.api.Dialect;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead;
import org.eclipse.daanse.sql.jdbc.extract.common.BatchSink;
import org.eclipse.daanse.sql.jdbc.extract.common.Columns;
import org.eclipse.daanse.sql.jdbc.extract.common.Extract;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractPlanner;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractProfile;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractProfile.Schedule;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractResult;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractTarget;
import org.eclipse.daanse.sql.jdbc.extract.common.Source;
import org.eclipse.daanse.sql.jdbc.extract.common.StatementRead;
import org.eclipse.daanse.sql.jdbc.extract.common.TableRead;
import org.eclipse.daanse.sql.jdbc.extract.into.parquet.ParquetTarget;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.model.schema.TableReference;

/**
 * Measures the ways of reading a list of tables on one moment against a database: connections, parts per
 * connection, fetch size, thread kind and how the tables share the connections. Every read goes through
 * {@link Extract}, as a production read does. {@link BenchReport} writes the measurements, a summary and the fastest
 * settings as a fixed profile ({@link ExtractProfile}); {@link BenchMain} is the command line.
 *
 * <p>The staged mode varies one setting at a time, keeps the best and goes on; then it measures more connections
 * around the best number. The full mode measures every combination. Both end by measuring the two best variants
 * once more. Every read must return the same rows per table as the first one; a variant that does not is marked.</p>
 */
public final class ExtractBench {

    /**
     * A table, or a statement, to read; the key column lets a database without storage ranges cut a table by key.
     */
    public record Table(Source source) {

        /** The name the results carry. */
        public String name() {
            return source.name();
        }

        /**
         * {@code schema.table}, {@code schema.table:key} or {@code name=SELECT ...}. Names are written as the
         * database stores them (Oracle keeps unquoted names in upper case, PostgreSQL in lower case); a statement is
         * read whole.
         */
        public static Table parse(String spec) {
            String s = spec.trim();
            int eq = s.indexOf('=');
            if (eq > 0 && s.substring(eq + 1).trim().toLowerCase(Locale.ROOT).startsWith("select")) {
                return new Table(new StatementRead(s.substring(0, eq).trim(), s.substring(eq + 1).trim()));
            }
            int colon = s.lastIndexOf(':');
            String table = colon > 0 ? s.substring(0, colon).trim() : s;
            String key = colon > 0 ? s.substring(colon + 1).trim() : null;
            int dot = table.lastIndexOf('.');
            TableReference reference = dot > 0
                    ? new TableReference(Optional.of(new SchemaReference(table.substring(0, dot))), table.substring(dot + 1))
                    : new TableReference(table);
            TableRead read = TableRead.of(reference).named(table);
            return new Table(key == null ? read : read.keyColumn(key));
        }
    }

    /** One combination of settings. */
    public record Variant(int connections, int partsPerConnection, int fetchSize, boolean virtualThreads,
            Schedule schedule) {

        /** The profile of this variant; a bench reads a database without a fixed moment too. */
        public ExtractProfile profile(String note) {
            return ExtractProfile.recommended(connections, connections, connections).toBuilder().connections(connections)
                    .partsPerConnection(partsPerConnection).fetchSize(fetchSize).virtualThreads(virtualThreads)
                    .schedule(schedule).allowInconsistent(true).note(note).build();
        }

        Variant connections(int c) {
            return new Variant(c, partsPerConnection, fetchSize, virtualThreads, schedule);
        }

        Variant parts(int p) {
            return new Variant(connections, p, fetchSize, virtualThreads, schedule);
        }

        Variant fetch(int f) {
            return new Variant(connections, partsPerConnection, f, virtualThreads, schedule);
        }

        Variant threads(boolean v) {
            return new Variant(connections, partsPerConnection, fetchSize, v, schedule);
        }

        Variant schedule(Schedule s) {
            return new Variant(connections, partsPerConnection, fetchSize, virtualThreads, s);
        }

        String label() {
            return String.format(Locale.ROOT, "%3d connections, %2d parts/conn, fetch %,7d, %-8s threads, %s",
                    connections, partsPerConnection, fetchSize, virtualThreads ? "virtual" : "platform",
                    schedule.name().toLowerCase(Locale.ROOT));
        }
    }

    /** The best of the repeated reads of one variant. */
    public record Result(String stage, Variant variant, long millis, long rows, double clientCores, String problem) {

        /** The rows read per second. */
        public double rowsPerSecond() {
            return millis > 0 ? rows * 1000.0 / millis : 0;
        }

        /** Whether every read gave each table the rows of the first read. */
        public boolean ok() {
            return problem == null;
        }
    }

    /** Whether the bench varies one setting at a time or measures every combination. */
    public enum Mode {
        /** One setting at a time, the best kept. */
        STAGED,
        /** Every combination. */
        FULL
    }

    /** What happens to the rows: only counted, or written to Parquet files that are deleted after each read. */
    public enum Sink {
        /** The rows are only counted. */
        COUNT,
        /** The rows are written to Parquet files, deleted after each read. */
        PARQUET
    }

    /** The values to try, and how. */
    /**
     * @param serverCores the cores of the database server, or 0 where they are not known; the report names them and
     *                    sets the measured best beside the recommendation for the client and the server
     */
    public record Settings(List<Integer> connections, List<Integer> partsPerConnection, List<Integer> fetchSizes,
            List<Boolean> virtualThreads, List<Schedule> schedules, int repeat, Mode mode, Sink sink,
            Duration limit, int serverCores) {

        /** Connections from a quarter to twice the client cores, the measured fetch sizes, all thread kinds and schedules. */
        public static Settings defaults(int cpus) {
            Set<Integer> c = new LinkedHashSet<>();
            for (double f : new double[] { 0.25, 0.5, 1, 1.5, 2 }) {
                c.add(Math.max(1, (int) Math.round(cpus * f)));
            }
            return new Settings(List.copyOf(c), List.of(1, 2, 4), List.of(2_000, 10_000, 50_000), List.of(false, true),
                    List.of(Schedule.values()), 2, Mode.STAGED, Sink.COUNT, Duration.ofHours(6), 0);
        }
    }

    private final DataSource source;
    private final Dialect dialect;
    private final List<Table> tables;
    private final Settings settings;
    private final Path out;
    private final PrintStream log;
    private final List<Result> results = new ArrayList<>();
    private final Map<Variant, Result> done = new HashMap<>();
    private final Map<String, Long> reference = new LinkedHashMap<>();
    private final Map<Variant, ExtractResult> lastReads = new HashMap<>();
    private List<ExtractPlanner.Estimate> estimates;
    private Instant deadline;

    /** A bench over {@code tables} of {@code source}: it writes into {@code out} and logs to {@code log}. */
    public ExtractBench(DataSource source, Dialect dialect, List<Table> tables, Settings settings, Path out,
            PrintStream log) {
        this.source = source;
        this.dialect = dialect;
        this.tables = List.copyOf(tables);
        this.settings = settings;
        this.out = out;
        this.log = log;
    }

    /**
     * Measures, writes {@code results.csv}, {@code summary.md} and {@code extract-profile.properties} into the output
     * folder, and gives the best result.
     */
    public Result run() throws Exception {
        Files.createDirectories(out);
        deadline = Instant.now().plus(settings.limit());
        estimates = estimate();
        logTables();
        Result best = settings.mode() == Mode.FULL ? full() : staged();
        if (best == null) {
            throw new IllegalStateException("no variant read every table: see " + out.resolve("results.csv"));
        }
        Result confirmed = confirm();
        new BenchReport(source, dialect, tables, settings, out, log, results, reference, estimates,
                lastReads.get(confirmed.variant())).write(confirmed);
        return confirmed;
    }

    /** Every measurement so far. */
    public List<Result> results() {
        return List.copyOf(results);
    }

    private List<ExtractPlanner.Estimate> estimate() throws Exception {
        try (ConsistentRead read = ConsistentRead.open(source, dialect.consistentReadGenerator(),
                ConsistentRead.Options.parallel(1).allowingInconsistent())) {
            return ExtractPlanner.estimate(read, dialect, sources());
        }
    }

    private String sizeClass(int i) {
        return sizeClass(estimates, i);
    }

    /** large: at least a tenth of all bytes; small: below a hundredth; the others medium. */
    static String sizeClass(List<ExtractPlanner.Estimate> estimates, int i) {
        long total = estimates.stream().mapToLong(ExtractPlanner.Estimate::size).filter(x -> x > 0).sum();
        long own = estimates.get(i).size();
        if (own < 0 || total <= 0) {
            return "unknown";
        }
        double share = own / (double) total;
        return share >= 0.10 ? "large" : share < 0.01 ? "small" : "medium";
    }

    private void logTables() {
        Map<String, Long> classes = new LinkedHashMap<>();
        for (int i = 0; i < tables.size(); i++) {
            classes.merge(sizeClass(i), 1L, Long::sum);
        }
        log.println("-- tables: " + classes.entrySet().stream().map(e -> e.getValue() + " " + e.getKey())
                .collect(Collectors.joining(", ")) + " (from the statistics of the database)");
        for (int i = 0; i < tables.size(); i++) {
            ExtractPlanner.Estimate e = estimates.get(i);
            log.printf(Locale.ROOT, "   %-40s %-7s %,15d rows %,17d bytes  %s%n", tables.get(i).name(), sizeClass(i),
                    e.rows(), e.bytes(), e.splittable() ? "splittable" : "read whole");
        }
    }

    private List<Source> sources() {
        return tables.stream().map(Table::source).toList();
    }

    private <T> T preferred(List<T> values, T wanted) {
        return values.contains(wanted) ? wanted : values.get(0);
    }

    private Result staged() throws Exception {
        Variant v = new Variant(settings.connections().get(0), preferred(settings.partsPerConnection(), 2),
                preferred(settings.fetchSizes(), 10_000), preferred(settings.virtualThreads(), false),
                preferred(settings.schedules(), Schedule.SHARED));
        v = best("connections", settings.connections().stream().map(v::connections).toList(), v);
        v = best("fetch size", settings.fetchSizes().stream().map(v::fetch).toList(), v);
        v = best("parts per connection", settings.partsPerConnection().stream().map(v::parts).toList(), v);
        v = best("thread kind", settings.virtualThreads().stream().map(v::threads).toList(), v);
        v = best("schedule", settings.schedules().stream().map(v::schedule).toList(), v);
        Set<Integer> around = new LinkedHashSet<>();
        for (double f : new double[] { 0.75, 0.875, 1.125, 1.25 }) {
            around.add(Math.max(1, (int) Math.round(v.connections() * f)));
        }
        Variant at = v;
        best("connections around the best", around.stream().map(at::connections).toList(), v);
        return bestSoFar();
    }

    private Result full() throws Exception {
        for (int c : settings.connections()) {
            for (int p : settings.partsPerConnection()) {
                for (int f : settings.fetchSizes()) {
                    for (boolean t : settings.virtualThreads()) {
                        for (Schedule s : settings.schedules()) {
                            measure("full", new Variant(c, p, f, t, s));
                        }
                    }
                }
            }
        }
        return bestSoFar();
    }

    /** Measures {@code variants} and gives the best of them, or {@code fallback} when none read every table. */
    private Variant best(String stage, List<Variant> variants, Variant fallback) throws Exception {
        log.println("-- " + stage);
        Result best = null;
        for (Variant v : variants) {
            Result r = measure(stage, v);
            if (r != null && r.ok() && (best == null || r.rowsPerSecond() > best.rowsPerSecond())) {
                best = r;
            }
        }
        return best != null ? best.variant() : fallback;
    }

    private Result bestSoFar() {
        return results.stream().filter(Result::ok).max(Comparator.comparingDouble(Result::rowsPerSecond)).orElse(null);
    }

    /** The two best variants once more, with one read more than before; the better of the two. */
    private Result confirm() throws Exception {
        log.println("-- confirmation of the two best");
        List<Variant> top = results.stream().filter(Result::ok)
                .sorted(Comparator.comparingDouble(Result::rowsPerSecond).reversed()).map(Result::variant).distinct()
                .limit(2).toList();
        Result best = null;
        for (Variant v : top) {
            Result r = run("confirmation", v, settings.repeat() + 1);
            if (r.ok() && (best == null || r.rowsPerSecond() > best.rowsPerSecond())) {
                best = r;
            }
        }
        return best != null ? best : bestSoFar();
    }

    private Result measure(String stage, Variant v) throws Exception {
        Result known = done.get(v);
        if (known != null) {
            return known;
        }
        if (Instant.now().isAfter(deadline)) {
            log.println("   time limit reached, skipped: " + v.label());
            return null;
        }
        Result r = run(stage, v, settings.repeat());
        done.put(v, r);
        return r;
    }

    private Result run(String stage, Variant v, int repeat) {
        long best = Long.MAX_VALUE, rows = 0;
        double cores = -1;
        String problem = null;
        for (int rep = 0; rep < repeat && problem == null; rep++) {
            long cpu0 = processCpuNanos(), t0 = System.nanoTime();
            try {
                Map<String, Long> perTable = readOnce(v);
                long wall = System.nanoTime() - t0, cpu = processCpuNanos() - cpu0;
                problem = check(perTable);
                if (wall / 1_000_000 < best) {
                    best = Math.max(1, wall / 1_000_000);
                    rows = perTable.values().stream().mapToLong(Long::longValue).sum();
                    cores = cpu0 < 0 ? -1 : cpu / (double) wall;
                }
            } catch (Exception e) {
                problem = String.valueOf(e.getMessage()).lines().findFirst().orElse(e.getClass().getSimpleName());
            }
        }
        Result r = new Result(stage, v, best == Long.MAX_VALUE ? 0 : best, rows, cores, problem);
        results.add(r);
        log.printf(Locale.ROOT, "%s  %8d ms  %7.2f M rows/s  client %5.1f cores%s%n", v.label(), r.millis(),
                r.rowsPerSecond() / 1e6, cores, problem == null ? "" : "   ! " + problem);
        return r;
    }

    /**
     * One read of every table through {@link Extract} with the settings of {@code v}, so that the bench measures the
     * way production reads; the rows per table.
     */
    private Map<String, Long> readOnce(Variant v) throws Exception {
        Path files = out.resolve("parquet-scratch");
        ExtractTarget target = settings.sink() == Sink.PARQUET
                ? ParquetTarget.at(files).codec("zstd").fileRows(1_000_000).rowGroupRows(122_880).threads(1)
                : new CountTarget();
        try {
            Extract extract = Extract.from(source, dialect).profile(v.profile(""));
            for (Source s : sources()) {
                extract.source(s);
            }
            ExtractResult read = extract.into(target).run();
            lastReads.put(v, read);
            Map<String, Long> perTable = new LinkedHashMap<>();
            for (ExtractResult.SourceResult r : read.sources()) {
                if (!r.succeeded()) {
                    throw new IllegalStateException(r.name() + ": " + r.failure());
                }
                perTable.put(r.name(), r.rows());
            }
            return perTable;
        } finally {
            deleteTree(files);
        }
    }

    /** Takes the rows and keeps nothing: the result counts them. */
    private static final class CountTarget implements ExtractTarget {

        @Override
        public BatchSink open(String source, int part, Columns columns) {
            return batch -> {
            };
        }
    }

    /** {@code null} when every table gave the rows of the first good read, else what differs. */
    private String check(Map<String, Long> perTable) {
        if (reference.isEmpty()) {
            reference.putAll(perTable);
            return null;
        }
        List<String> differ = new ArrayList<>();
        for (Map.Entry<String, Long> e : reference.entrySet()) {
            Long got = perTable.get(e.getKey());
            if (!e.getValue().equals(got)) {
                differ.add(e.getKey() + " " + got + " instead of " + e.getValue());
            }
        }
        return differ.isEmpty() ? null : "rows differ: " + String.join(", ", differ);
    }

    private static long processCpuNanos() {
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            return os.getProcessCpuTime();
        }
        return -1;
    }

    private static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

}

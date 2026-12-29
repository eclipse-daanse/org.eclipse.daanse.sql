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
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.api.Dialect;
import org.eclipse.daanse.sql.dialect.api.generator.ConsistentReadGenerator;
import org.eclipse.daanse.sql.jdbc.extract.bench.ExtractBench.Result;
import org.eclipse.daanse.sql.jdbc.extract.bench.ExtractBench.Settings;
import org.eclipse.daanse.sql.jdbc.extract.bench.ExtractBench.Sink;
import org.eclipse.daanse.sql.jdbc.extract.bench.ExtractBench.Table;
import org.eclipse.daanse.sql.jdbc.extract.bench.ExtractBench.Variant;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractPlanner;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractProfile;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractResult;

/**
 * What a bench writes into its folder: every measurement ({@code results.csv}), a readable summary
 * ({@code summary.md}) and the fastest settings as a fixed profile for production reads
 * ({@code extract-profile.properties}).
 */
final class BenchReport {

    private final DataSource source;
    private final Dialect dialect;
    private final List<Table> tables;
    private final Settings settings;
    private final Path out;
    private final PrintStream log;
    private final List<Result> results;
    private final Map<String, Long> reference;
    private final List<ExtractPlanner.Estimate> estimates;
    private final ExtractResult bestRead;

    BenchReport(DataSource source, Dialect dialect, List<Table> tables, Settings settings, Path out,
            PrintStream log, List<Result> results, Map<String, Long> reference,
            List<ExtractPlanner.Estimate> estimates, ExtractResult bestRead) {
        this.source = source;
        this.dialect = dialect;
        this.tables = tables;
        this.settings = settings;
        this.out = out;
        this.log = log;
        this.results = results;
        this.reference = reference;
        this.estimates = estimates;
        this.bestRead = bestRead;
    }

    /** The CPU limit of the client's control group, as text for the report, or empty where there is none. */
    static String cpuLimit() {
        try {
            Path max = Path.of("/sys/fs/cgroup/cpu.max");
            if (!Files.isReadable(max)) {
                return "";
            }
            String[] parts = Files.readString(max).trim().split("\\s+");
            if (parts.length != 2 || parts[0].equals("max")) {
                return " (no CPU limit)";
            }
            double cores = Double.parseDouble(parts[0]) / Double.parseDouble(parts[1]);
            return String.format(Locale.ROOT, " (CPU limit %.1f cores)", cores);
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }

    void write(Result best) throws Exception {
        try (PrintWriter csv = new PrintWriter(Files.newBufferedWriter(out.resolve("results.csv"), StandardCharsets.UTF_8))) {
            csv.println("stage,connections,partsPerConnection,fetchSize,threads,schedule,millis,rowsPerSecond,rows,clientCores,problem");
            for (Result r : results) {
                Variant v = r.variant();
                csv.printf(Locale.ROOT, "%s,%d,%d,%d,%s,%s,%d,%.0f,%d,%.1f,%s%n", r.stage(), v.connections(),
                        v.partsPerConnection(), v.fetchSize(), v.virtualThreads() ? "virtual" : "platform",
                        v.schedule(), r.millis(), r.rowsPerSecond(), r.rows(), r.clientCores(),
                        r.problem() == null ? "" : '"' + r.problem().replace("\"", "'") + '"');
            }
        }
        String product, version, moment;
        try (Connection c = source.getConnection()) {
            DatabaseMetaData md = c.getMetaData();
            product = md.getDatabaseProductName();
            version = md.getDatabaseProductVersion().lines().findFirst().orElse("");
        }
        ConsistentReadGenerator.Sharing sharing = dialect.consistentReadGenerator().sharing();
        moment = switch (sharing) {
            case CONNECTIONS -> "every connection reads one moment";
            case STATEMENTS -> "every table statement names one moment; a source that cannot sends the read to one connection";
            case ONE_CONNECTION -> "one moment on one connection; parallel reads are not on one moment";
            case NONE -> "no fixed moment: each connection reads as of its own start";
        };
        int cpus = Runtime.getRuntime().availableProcessors();
        String limit = cpuLimit();
        int server = settings.serverCores();
        String when = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        long totalRows = reference.values().stream().mapToLong(Long::longValue).sum();
        String note = String.format(Locale.ROOT, "measured %s against %s %s, %d tables, %,d rows, client %d cores%s: %.2f M rows/s",
                when, product, version, tables.size(), totalRows, cpus, server > 0 ? ", server " + server + " cores" : "",
                best.rowsPerSecond() / 1e6);
        ExtractProfile profile = best.variant().profile(note);
        profile.save(out.resolve("extract-profile.properties"));

        StringBuilder md = new StringBuilder();
        md.append("# Extract benchmark\n\n");
        md.append("- When: ").append(when).append('\n');
        md.append("- Database: ").append(product).append(' ').append(version).append(" (").append(dialect.getClass().getSimpleName()).append(")\n");
        md.append("- Moment: ").append(moment).append('\n');
        md.append("- Client: ").append(cpus).append(" cores for the JVM").append(limit).append(", Java ")
                .append(Runtime.version()).append('\n');
        md.append("- Server: ").append(server > 0 ? server + " cores" : "cores not given (--server-cores)").append('\n');
        if (server > 0) {
            ExtractProfile r = ExtractProfile.recommended(cpus, server, Integer.MAX_VALUE);
            md.append(String.format(Locale.ROOT,
                    "- Recommended for these cores: %d connections, fetch %,d, %s threads; measured best: %d, fetch %,d, %s%n",
                    r.connections(), r.fetchSize(), r.virtualThreads() ? "virtual" : "platform",
                    best.variant().connections(), best.variant().fetchSize(),
                    best.variant().virtualThreads() ? "virtual" : "platform"));
        }
        md.append("- Compare measurements only under the same client and server cores.\n");
        md.append("- Mode: ").append(settings.mode()).append(", rows ").append(settings.sink() == Sink.COUNT ? "counted" : "written to Parquet")
                .append(", best of ").append(settings.repeat()).append(" reads per variant\n\n");
        md.append("## Tables, and how each was read with the best settings\n\n");
        md.append("Size class from the statistics: large = at least 10 % of all bytes, small = below 1 %.\n\n");
        md.append("| Table | Class | Rows (statistics) | Bytes (statistics) | Rows read | Split | Parts | Longest part ms |\n|---|---|---|---|---|---|---|---|\n");

        for (int i = 0; i < tables.size(); i++) {
            ExtractPlanner.Estimate e = estimates.get(i);
            String name = tables.get(i).name();
            ExtractResult.SourceResult r = bestRead == null ? null
                    : bestRead.sources().stream().filter(x -> x.name().equals(name)).findFirst().orElse(null);
            md.append(String.format(Locale.ROOT, "| %s | %s | %,d | %,d | %,d | %s | %s | %s |%n", name, ExtractBench.sizeClass(estimates, i), e.rows(),
                    e.bytes(), reference.getOrDefault(name, -1L), r == null ? "" : r.split().name().toLowerCase(Locale.ROOT), r == null ? "" : r.parts(),
                    r == null ? "" : r.longestPart().toMillis()));
        }
        Map<String, List<Result>> byStage = results.stream()
                .collect(Collectors.groupingBy(Result::stage, LinkedHashMap::new, Collectors.toList()));
        for (Map.Entry<String, List<Result>> e : byStage.entrySet()) {
            md.append("\n## ").append(e.getKey()).append("\n\n| Connections | Parts/conn | Fetch | Threads | Schedule | ms | M rows/s | Client cores | Problem |\n|---|---|---|---|---|---|---|---|---|\n");
            for (Result r : e.getValue()) {
                Variant v = r.variant();
                md.append(String.format(Locale.ROOT, "| %d | %d | %,d | %s | %s | %d | %.2f | %.1f | %s |%n", v.connections(),
                        v.partsPerConnection(), v.fetchSize(), v.virtualThreads() ? "virtual" : "platform",
                        v.schedule().name().toLowerCase(Locale.ROOT), r.millis(), r.rowsPerSecond() / 1e6, r.clientCores(),
                        r.problem() == null ? "" : r.problem()));
            }
        }
        md.append("\n## Best\n\n").append(best.variant().label().trim()).append(String.format(Locale.ROOT, ": %.2f M rows/s (%d ms)%n%n",
                best.rowsPerSecond() / 1e6, best.millis()));
        md.append("Profile for production reads (`extract-profile.properties`):\n\n```\n");
        md.append(Files.readString(out.resolve("extract-profile.properties"), StandardCharsets.UTF_8).lines()
                .filter(l -> !l.startsWith("#")).collect(Collectors.joining("\n"))).append("\n```\n");
        Files.writeString(out.resolve("summary.md"), md, StandardCharsets.UTF_8);
        log.println("-- best: " + best.variant().label().trim() + String.format(Locale.ROOT, ", %.2f M rows/s", best.rowsPerSecond() / 1e6));
        log.println("-- written: " + out.resolve("summary.md") + ", results.csv, extract-profile.properties");
    }

}

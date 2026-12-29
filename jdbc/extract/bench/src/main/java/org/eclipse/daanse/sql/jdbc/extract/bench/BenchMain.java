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

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.api.Dialect;
import org.eclipse.daanse.sql.dialect.api.DialectFactories;
import org.eclipse.daanse.sql.dialect.api.DialectFactory;
import org.eclipse.daanse.sql.dialect.db.common.AnsiDialect;
import org.eclipse.daanse.sql.jdbc.extract.bench.ExtractBench.Mode;
import org.eclipse.daanse.sql.jdbc.extract.bench.ExtractBench.Settings;
import org.eclipse.daanse.sql.jdbc.extract.bench.ExtractBench.Sink;
import org.eclipse.daanse.sql.jdbc.extract.bench.ExtractBench.Table;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractProfile.Schedule;

/**
 * The command line of the bench: its arguments, the data source and the dialect, which is found at runtime among the
 * dialect modules on the class path.
 */
public final class BenchMain {

    private BenchMain() {
    }

    /** A data source over a JDBC URL. */
    public record UrlDataSource(String url, String user, String password) implements DataSource {
        public Connection getConnection() throws SQLException {
            return user == null ? DriverManager.getConnection(url) : DriverManager.getConnection(url, user, password);
        }

        public Connection getConnection(String u, String p) throws SQLException {
            return DriverManager.getConnection(url, u, p);
        }

        public PrintWriter getLogWriter() {
            return null;
        }

        public void setLogWriter(PrintWriter out) {
        }

        public void setLoginTimeout(int seconds) {
        }

        public int getLoginTimeout() {
            return 0;
        }

        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException();
        }

        public <T> T unwrap(Class<T> iface) throws SQLException {
            throw new SQLException("not a wrapper");
        }

        public boolean isWrapperFor(Class<?> iface) {
            return false;
        }

        @Override
        public String toString() {
            return "UrlDataSource[" + url + ", user " + user + "]";
        }
    }

    private static final String USAGE = """
            ExtractBench: finds the fastest way to read a list of tables against a database.

                --url <jdbc url>                  required
                --user <name>
                --password-env <VAR> | --password-file <file>    the password is never printed
                --tables <t1,t2,...>              schema.table, schema.table:key, or name=SELECT ...
                --tables-file <file>              one table per line, same forms; # starts a comment
                --connections <n,n,...>           default: 1/4, 1/2, 1, 1.5, 2 times the client cores
                --parts-per-connection <n,...>    default 1,2,4
                --fetch <n,...>                   default 2000,10000,50000
                --threads <platform,virtual>      default both
                --schedule <sequential,shared,interleaved,largest_first>   default all
                --repeat <n>                      reads per variant, the best counts; default 2
                --mode <staged|full>              default staged
                --sink <count|parquet>            default count
                --max-minutes <n>                 no new variant after that; default 360
                --server-cores <n>                the cores of the database server, for the report
                --out <dir>                       default ./extract-bench-<time>
            """;

    /** Runs the bench; called without its arguments it prints how to call it. */
    public static void main(String[] args) throws Exception {
        Map<String, String> a = new HashMap<>();
        for (int i = 0; i < args.length; i++) {
            if (!args[i].startsWith("--") || i + 1 >= args.length) {
                System.err.println(USAGE);
                System.exit(2);
            }
            a.put(args[i].substring(2), args[++i]);
        }
        if (!a.containsKey("url") || !(a.containsKey("tables") || a.containsKey("tables-file"))) {
            System.err.println(USAGE);
            System.exit(2);
        }
        String password = a.containsKey("password-env") ? System.getenv(a.get("password-env"))
                : a.containsKey("password-file") ? Files.readString(Path.of(a.get("password-file"))).strip() : null;
        List<Table> tables = new ArrayList<>();
        List<String> specs = a.containsKey("tables") ? Arrays.asList(a.get("tables").split(","))
                : Files.readAllLines(Path.of(a.get("tables-file")));
        for (String spec : specs) {
            if (!spec.isBlank() && !spec.strip().startsWith("#")) {
                tables.add(Table.parse(spec));
            }
        }
        Settings d = Settings.defaults(Runtime.getRuntime().availableProcessors());
        Settings settings = new Settings(ints(a.get("connections"), d.connections()),
                ints(a.get("parts-per-connection"), d.partsPerConnection()), ints(a.get("fetch"), d.fetchSizes()),
                a.containsKey("threads") ? Arrays.stream(a.get("threads").split(",")).map(s -> s.trim().equalsIgnoreCase("virtual")).distinct().toList()
                        : d.virtualThreads(),
                a.containsKey("schedule") ? Arrays.stream(a.get("schedule").split(",")).map(s -> Schedule.valueOf(s.trim().toUpperCase(Locale.ROOT))).toList()
                        : d.schedules(),
                Integer.parseInt(a.getOrDefault("repeat", "2")),
                Mode.valueOf(a.getOrDefault("mode", "staged").toUpperCase(Locale.ROOT)),
                Sink.valueOf(a.getOrDefault("sink", "count").toUpperCase(Locale.ROOT)),
                Duration.ofMinutes(Long.parseLong(a.getOrDefault("max-minutes", "360"))),
                Integer.parseInt(a.getOrDefault("server-cores", "0")));
        Path out = Path.of(a.getOrDefault("out",
                "extract-bench-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))));
        UrlDataSource ds = new UrlDataSource(a.get("url"), a.get("user"), password);
        Dialect dialect;
        try (Connection c = ds.getConnection()) {
            dialect = dialectOf(c);
        }
        System.out.println("ExtractBench: " + ds + ", " + tables.size() + " tables, dialect "
                + dialect.getClass().getSimpleName() + ", " + settings.mode() + ", output " + out.toAbsolutePath());
        new ExtractBench(ds, dialect, tables, settings, out, System.out).run();
    }

    /**
     * {@return the dialect of the database behind the connection, the ANSI dialect where no dialect module on the
     * class path serves that database}
     *
     * @param connection whose metadata name the database
     * @throws SQLException when the metadata cannot be read
     */
    static Dialect dialectOf(Connection connection) throws SQLException {
        Optional<DialectFactory> factory = DialectFactories.forConnection(connection);
        return factory.isPresent() ? factory.get().createDialect(connection) : new AnsiDialect(connection);
    }

    private static List<Integer> ints(String csv, List<Integer> fallback) {
        return csv == null ? fallback : Arrays.stream(csv.split(",")).map(s -> Integer.parseInt(s.trim())).toList();
    }
}

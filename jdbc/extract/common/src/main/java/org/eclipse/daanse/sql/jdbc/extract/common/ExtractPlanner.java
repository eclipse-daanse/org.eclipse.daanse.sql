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
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.eclipse.daanse.sql.dialect.api.Dialect;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead.Outcome;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead.Read;

/**
 * Decides, from what is known about the sources before they are read, into how many parts each table is cut: the
 * parts of all connections are spread over the tables by their size, a small table gets one, and no part is smaller
 * than {@link Budget#minPartBytes()}. How many connections read is the profile's choice
 * ({@link ExtractProfile#recommended(int, int, int)}); how large files grow is the target's.
 */
public final class ExtractPlanner {

    /**
     * What is known about one source. A negative number is unknown.
     *
     * @param bytes      about how many bytes the rows take in the database
     * @param splittable whether the source can be cut into parts: a table
     */
    public record Estimate(String name, long rows, long bytes, int columns, boolean splittable) {

        private static final int BYTES_PER_VALUE = 8;

        /** About how many bytes one row takes: from the statistics, else eight bytes a column. */
        public double rowBytes() {
            if (rows > 0 && bytes > 0) {
                return Math.max(1, (double) bytes / rows);
            }
            return (columns > 0 ? columns : 8) * (double) BYTES_PER_VALUE;
        }

        /** About how many bytes the source takes, or -1 when neither bytes nor rows are known. */
        public long size() {
            if (bytes >= 0) {
                return bytes;
            }
            return rows >= 0 ? (long) (rows * rowBytes()) : -1;
        }
    }

    /**
     * @param connections        the connections that read
     * @param partsPerConnection parts per connection on average, so that a slow part does not hold the end
     * @param minPartBytes       the smallest part worth its own connection time
     */
    public record Budget(int connections, int partsPerConnection, long minPartBytes) {

        /** Checks the components. */
        public Budget {
            if (connections < 1 || partsPerConnection < 1 || minPartBytes < 1) {
                throw new IllegalArgumentException("every budget value must be positive");
            }
        }
    }

    /** How many parts one source is cut into. */
    public record Assignment(String name, int parts, long rows) {
    }

    /** The parts of each source, in the order of the sources, for {@code connections} connections. */
    public record Plan(int connections, List<Assignment> assignments) {

        /** The sources with the parts of this plan: each table gets its parts, a statement stays as it is. */
        public List<Source> apply(List<? extends Source> sources) {
            List<Source> out = new ArrayList<>(sources.size());
            for (int i = 0; i < sources.size(); i++) {
                Source source = sources.get(i);
                out.add(source instanceof TableRead t ? t.parts(assignments.get(i).parts()).rows(assignments.get(i).rows())
                        : source);
            }
            return out;
        }
    }

    private ExtractPlanner() {
    }

    /** Cuts each table into parts by its share of all bytes, within {@code budget}; a statement is one part. */
    public static Plan plan(List<Estimate> estimates, Budget budget) {
        long[] bytes = new long[estimates.size()];
        long total = 0;
        for (int i = 0; i < estimates.size(); i++) {
            long size = estimates.get(i).size();
            bytes[i] = size >= 0 ? size : budget.minPartBytes();
            total += bytes[i];
        }
        long targetParts = (long) budget.connections() * budget.partsPerConnection();
        List<Assignment> out = new ArrayList<>();
        for (int i = 0; i < estimates.size(); i++) {
            Estimate e = estimates.get(i);
            int parts = 1;
            if (e.splittable() && total > 0) {
                long share = Math.round((double) targetParts * bytes[i] / total);
                long bySize = Math.max(1, bytes[i] / budget.minPartBytes());
                parts = (int) Math.max(1, Math.min(share, bySize));
            }
            out.add(new Assignment(e.name(), parts, e.rows()));
        }
        return new Plan(budget.connections(), out);
    }

    /**
     * Reads the statistics of the tables on the moment of {@code read}; statements, and tables without statistics,
     * get unknown numbers.
     */
    public static List<Estimate> estimate(ConsistentRead read, Dialect dialect, List<? extends Source> sources)
            throws InterruptedException {
        List<Estimate> out = new ArrayList<>();
        List<Read<long[]>> reads = new ArrayList<>();
        List<Integer> at = new ArrayList<>();
        for (Source source : sources) {
            boolean table = source instanceof TableRead;
            Optional<String> stats = source instanceof TableRead t
                    ? dialect.tableStatisticsGenerator().estimateQuery(t.table())
                    : Optional.empty();
            out.add(new Estimate(source.name(), -1, -1, -1, table));
            if (stats.isPresent()) {
                at.add(out.size() - 1);
                String query = stats.get();
                reads.add(new Read<>(source.name(), c -> two(read, c, query)));
            }
        }
        List<Outcome<long[]>> found = read.run(reads);
        for (int i = 0; i < at.size(); i++) {
            Outcome<long[]> o = found.get(i);
            if (o.succeeded() && o.value() != null) {
                Estimate e = out.get(at.get(i));
                out.set(at.get(i), new Estimate(e.name(), o.value()[0], o.value()[1], e.columns(), e.splittable()));
            }
        }
        return out;
    }

    private static long[] two(ConsistentRead read, Connection c, String query) throws Exception {
        try (Statement s = read.statement(c); ResultSet rs = s.executeQuery(query)) {
            if (!rs.next()) {
                return null;
            }
            return new long[] { rs.getLong(1), rs.getLong(2) };
        }
    }
}

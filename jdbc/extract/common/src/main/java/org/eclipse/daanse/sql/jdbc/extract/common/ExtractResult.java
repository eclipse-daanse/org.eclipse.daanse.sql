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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;

import org.eclipse.daanse.sql.jdbc.extract.common.ParallelExtract.Split;

/**
 * What an extract did: the profile it ran with, the parts it planned, and per source how it was cut and read, its
 * rows, its files and a failure if it had one.
 *
 * @param moment  how the reads held one moment: its name and the connections on it, why they changed to one
 *                connection, or that there was none
 * @param time the whole run, from opening the moment to the last part
 */
public record ExtractResult(ExtractProfile profile, ExtractPlanner.Plan plan, String moment, List<SourceResult> sources,
        Duration time) {

    /**
     * One source.
     *
     * @param split       how it was cut
     * @param longestPart the time its slowest part took
     * @param files       the complete files the target wrote for it
     */
    public record SourceResult(String name, Split split, int parts, long rows, Duration longestPart, List<Path> files,
            Throwable failure) {

        /** Whether it ended without a failure. */
        public boolean succeeded() {
            return failure == null;
        }
    }

    /** Checks the components. */
    public ExtractResult {
        sources = List.copyOf(sources);
    }

    /** Whether every source was read whole. */
    public boolean succeeded() {
        return sources.stream().allMatch(SourceResult::succeeded);
    }

    /** The rows of all sources. */
    public long rows() {
        return sources.stream().mapToLong(SourceResult::rows).sum();
    }

    /** One source by its name. */
    public SourceResult source(String name) {
        return sources.stream().filter(s -> s.name().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("no source " + name));
    }

    /**
     * A readable report: connections and time, then per source how it was cut, its rows, its files and their size,
     * its slowest part and a failure if there was one.
     */
    public String report() {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT, "connections %d, %d ms, %,d rows%n", plan.connections(), time.toMillis(),
                rows()));
        sb.append("moment: ").append(moment).append('\n');
        sb.append(String.format(Locale.ROOT, "%-30s %-7s %6s %15s %6s %10s %10s  %s%n", "source", "split", "parts",
                "rows", "files", "MB", "longest ms", "failure"));
        for (SourceResult s : sources) {
            long bytes = 0;
            for (Path f : s.files()) {
                try {
                    bytes += Files.size(f);
                } catch (IOException e) {
                    // a file handed on and moved away is no longer counted
                }
            }
            sb.append(String.format(Locale.ROOT, "%-30s %-7s %6d %,15d %6d %10.1f %10d  %s%n", s.name(),
                    s.split().name().toLowerCase(Locale.ROOT), s.parts(), s.rows(), s.files().size(), bytes / 1e6,
                    s.longestPart().toMillis(), s.failure() == null ? "" : String.valueOf(s.failure().getMessage())));
        }
        return sb.toString();
    }
}

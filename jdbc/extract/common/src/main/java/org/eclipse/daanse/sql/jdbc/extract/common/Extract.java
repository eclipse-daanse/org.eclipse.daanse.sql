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

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.api.Dialect;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractProfile.Schedule;
import org.eclipse.daanse.sql.jdbc.extract.common.ParallelExtract.Report;
import org.eclipse.daanse.sql.model.schema.TableReference;

/**
 * The one entry point of an extract: tables and statements read on one moment of a database, in parallel parts,
 * into a target.
 *
 * <pre>{@code
 * ExtractResult result = Extract.from(dataSource, dialect)
 *         .table(new TableReference(schema, "sales"))
 *         .table(TableRead.of(orders).columns("id", "amount").filter("amount > 0"))
 *         .statement("per_store", "SELECT store, sum(amount) FROM sales GROUP BY store")
 *         .profile(ExtractProfile.load(path))
 *         .into(target)
 *         .run();
 * }</pre>
 *
 * <p>
 * The dialect brings what differs per database: the moment, the storage ranges, the statistics and the quoting. A
 * database without them still works: one connection, no common moment unless the profile allows it, tables read
 * whole. Every setting is a parameter of the {@link ExtractProfile}; nothing in this class names a database.
 */
public final class Extract {

    private final DataSource dataSource;
    private final Dialect dialect;
    private final List<Source> sources = new ArrayList<>();
    private ExtractProfile profile;
    private ExtractTarget target;

    private Extract(DataSource dataSource, Dialect dialect) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.dialect = Objects.requireNonNull(dialect, "dialect");
    }

    /** An extract from the database behind {@code dataSource}, which speaks {@code dialect}. */
    public static Extract from(DataSource dataSource, Dialect dialect) {
        return new Extract(dataSource, dialect);
    }

    /** A whole table, under its name. */
    public Extract table(TableReference table) {
        return source(TableRead.of(table));
    }

    /** A table, or some of its columns and rows. */
    public Extract table(TableRead table) {
        return source(table);
    }

    /** A statement of any form, read whole. */
    public Extract statement(String name, String sql) {
        return source(new StatementRead(name, sql));
    }

    /** A source; its name must be unique within the extract. */
    public Extract source(Source source) {
        sources.add(Objects.requireNonNull(source, "source"));
        return this;
    }

    /** The settings; without one, {@link ExtractProfile#builder()}'s recommendation for this machine. */
    public Extract profile(ExtractProfile profile) {
        this.profile = Objects.requireNonNull(profile, "profile");
        return this;
    }

    /** Changes some settings of the profile given so far, or of the recommendation. */
    public Extract profile(UnaryOperator<ExtractProfile.Builder> change) {
        this.profile = change.apply(current().toBuilder()).build();
        return this;
    }

    /** Where the rows go. */
    public Extract into(ExtractTarget target) {
        this.target = Objects.requireNonNull(target, "target");
        return this;
    }

    private ExtractProfile current() {
        return profile != null ? profile : ExtractProfile.builder().build();
    }

    /**
     * Opens the moment, reads every source into the target and closes both. A source that fails is reported in the
     * result and does not stop the others.
     *
     * @throws InterruptedException when the thread is interrupted; the running statements are cancelled
     */
    public ExtractResult run() throws Exception {
        if (target == null) {
            throw new IllegalStateException("no target: call into(...) first");
        }
        if (sources.isEmpty()) {
            throw new IllegalStateException("nothing to read: add a table or a statement");
        }
        Set<String> names = new HashSet<>();
        for (Source s : sources) {
            if (!names.add(s.name())) {
                throw new IllegalArgumentException("two sources are named " + s.name());
            }
        }
        ExtractProfile p = current();
        long start = System.nanoTime();
        try (ExtractTarget t = target;
                ConsistentRead read = ConsistentRead.open(dataSource, dialect.consistentReadGenerator(), p.readOptions())) {
            try {
                Optional<String> oneConnection = ParallelExtract.placeOnTheMoment(read, dialect, sources);
                if (oneConnection.isPresent()) {
                    // every source on the one connection that holds the moment: nothing gains from parts
                    p = p.toBuilder().connections(1).partsPerConnection(1).build();
                }
                String moment = !read.consistent() ? "none: each connection reads as of its own start"
                        : oneConnection.map(why -> "held by one connection's transaction, because " + why)
                                .orElseGet(() -> read.moment().map(m -> "named " + m + ", on " + read.connections()
                                        + " connections").orElse("held by the transaction of one connection"));
                List<ExtractPlanner.Estimate> estimates = ExtractPlanner.estimate(read, dialect, sources);
                t.prepare(p, estimates);
                List<ExtractPlanner.Assignment> assignments = new ArrayList<>();
                Map<String, Report> reports = new HashMap<>();
                if (p.schedule() == Schedule.SEQUENTIAL) {
                    // each source alone, so that it gets the parts of all connections
                    for (int i = 0; i < sources.size(); i++) {
                        ExtractPlanner.Plan alone = ExtractPlanner.plan(List.of(estimates.get(i)), p.budget());
                        assignments.add(alone.assignments().get(0));
                        for (Report r : ParallelExtract.run(read, dialect, alone.apply(List.of(sources.get(i))),
                                p.extractOptions(), t)) {
                            reports.put(r.name(), r);
                        }
                    }
                } else {
                    ExtractPlanner.Plan plan = ExtractPlanner.plan(estimates, p.budget());
                    assignments.addAll(plan.assignments());
                    List<Source> planned = plan.apply(sources);
                    if (p.schedule() == Schedule.LARGEST_FIRST) {
                        planned = largestFirst(planned, estimates);
                    }
                    for (Report r : ParallelExtract.run(read, dialect, planned, p.extractOptions(), t)) {
                        reports.put(r.name(), r);
                    }
                }
                t.complete();
                List<ExtractResult.SourceResult> results = new ArrayList<>();
                for (Source s : sources) {
                    Report r = reports.get(s.name());
                    results.add(new ExtractResult.SourceResult(r.name(), r.split(), r.parts(), r.rows(), r.time(),
                            t.files(r.name()), r.failure()));
                }
                return new ExtractResult(p, new ExtractPlanner.Plan(p.connections(), assignments), moment, results,
                        Duration.ofNanos(System.nanoTime() - start));
            } catch (Exception | Error e) {
                t.abort(e);
                throw e;
            }
        }
    }

    /** The sources ordered by their estimated size, largest first; sources of unknown size keep their order last. */
    static List<Source> largestFirst(List<Source> planned, List<ExtractPlanner.Estimate> estimates) {
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < planned.size(); i++) {
            order.add(i);
        }
        order.sort(Comparator.comparingLong((Integer i) -> -Math.max(-1, estimates.get(i).size())));
        List<Source> sorted = new ArrayList<>(planned.size());
        for (int i : order) {
            sorted.add(planned.get(i));
        }
        return sorted;
    }
}

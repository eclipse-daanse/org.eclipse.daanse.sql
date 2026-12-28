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

import java.nio.file.Path;
import java.util.List;

/**
 * Where the rows of an extract go: every {@code into.<target>} module implements it. A target opens one
 * {@link BatchSink} per part, on the thread that reads the part, and sees names and kinds of the columns, never a JDBC
 * type. {@link Extract} calls, in this order: {@link #prepare} once, {@link #open} per part, then {@link #complete}
 * when the read ended (also when some sources failed; the result says which) or {@link #abort} when the run itself
 * failed, and {@link #close} last.
 */
public interface ExtractTarget extends Sinks, AutoCloseable {

    /**
     * Before the first part: what the profile says and what is known about each source, so that a file target can
     * size its files and its writer threads.
     */
    default void prepare(ExtractProfile profile, List<ExtractPlanner.Estimate> estimates) throws Exception {
    }

    /** Every part has ended; whatever the target writes is complete when this returns. */
    default void complete() throws Exception {
    }

    /** The run failed as a whole; the target gives back what it holds. Does not throw. */
    default void abort(Throwable cause) {
    }

    /** The complete files written for {@code source}; empty for a target that writes no files. */
    default List<Path> files(String source) {
        return List.of();
    }

    @Override
    default void close() throws Exception {
    }
}

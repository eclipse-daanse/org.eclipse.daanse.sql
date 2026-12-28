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

/**
 * Takes the rows of one part of one source, batch by batch, on the thread that reads the part. A part ends exactly
 * once: with {@link #end()} when every row was read, or with {@link #abort(Throwable)} when the read or the sink
 * failed, also after a failed {@code end()}. No batch follows either.
 */
@FunctionalInterface
public interface BatchSink {

    /** The next rows of the part; the batch is not changed afterwards, and the sink may keep it. */
    void accept(ColumnBatch rows) throws Exception;

    /** Every row of the part was handed over; whatever the sink writes is complete when this returns. */
    default void end() throws Exception {
    }

    /**
     * The part failed; the sink gives back what it holds (threads, memory, open and half written files) and leaves
     * nothing incomplete behind. It does not throw.
     *
     * @param cause why the part failed
     */
    default void abort(Throwable cause) {
    }
}

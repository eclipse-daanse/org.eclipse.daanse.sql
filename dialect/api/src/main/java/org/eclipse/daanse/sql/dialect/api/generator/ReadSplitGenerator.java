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
package org.eclipse.daanse.sql.dialect.api.generator;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;

import org.eclipse.daanse.sql.model.schema.TableReference;

/**
 * Statements that cut the rows of a table into ranges by where they are stored, so that several connections read one
 * table at the same time and each reads only its own range. A database without such ranges offers none; a reader then
 * splits by a key, or reads the table whole.
 */
public interface ReadSplitGenerator {

    /**
     * Queries that cut {@code table} into about {@code parts} ranges, to be tried in order until one runs and gives
     * bounds: each gives the bounds between the ranges, one text per row, in the order of storage. The first range
     * ends before the first bound, the last starts at the last bound; no row from any of them means one range. A
     * table without storage of its own (a view, a foreign table) gives no row.
     *
     * @param table the table as the database stores its name
     * @param rows  the rows the table holds by its statistics, 0 or less when unknown; a database that cuts by a
     *              sample of rows takes as many as the parts need
     * @return the queries, the best first; empty when the database reads no such ranges
     */
    default List<String> rangesQueries(TableReference table, int parts, long rows) {
        return List.of();
    }

    /**
     * A condition that keeps the rows of {@code reference} stored from bound {@code lower}, inclusive, to bound
     * {@code upper}, exclusive; {@code null} leaves that end open.
     *
     * @param reference how the statement names the table, already quoted: its alias or its name
     */
    default Optional<String> range(String reference, String lower, String upper) {
        return Optional.empty();
    }

    /**
     * Prepares a statement that will run {@code sql} to read a part: a driver setting that makes a large read
     * cheaper, such as asking for the binary result format where it gives every column the same value, or streaming
     * where the driver would hold the whole result. It runs after the reader's own settings, such as the fetch size,
     * and may change them. Nothing by default; a driver that lacks the setting reads as before.
     */
    default void prepareRead(Statement statement, String sql) throws SQLException {
    }

    /**
     * Whether the driver's {@code getLong} throws where a whole number does not fit a {@code long}, rather than
     * wrapping it: then a whole number of 19 digits may be read as a {@code long}, and as a decimal where it throws.
     * False by default.
     */
    default boolean longOverflowThrows() {
        return false;
    }
}

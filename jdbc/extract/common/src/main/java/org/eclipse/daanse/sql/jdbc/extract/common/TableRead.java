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

import java.util.List;
import java.util.Objects;

import org.eclipse.daanse.sql.model.schema.TableReference;

/**
 * A table, or some of its columns and rows, read in parts where the database can cut it. The extract writes the
 * statement itself: {@code SELECT <columns> FROM <table> t WHERE (<filter>) AND (<range>)}, every name quoted by the
 * dialect.
 *
 * @param name      the name its rows are handed on under; the table's name by default
 * @param table     the table as the database stores its name
 * @param columns   the columns to read, as the database stores their names; empty for all
 * @param filter    a condition over the columns of this table, written in the dialect of the database, or
 *                  {@code null}; it may name the table by the alias {@code t}. It is set into every part as it is, so
 *                  it must not read the table a second time (a subquery over the same table could see another part)
 * @param keyColumn a whole-number column to cut by where the database has no storage ranges, or {@code null}
 * @param parts     the parts to cut it into, or 0 for the parts of the extract's options
 * @param rows      the rows the table holds by its statistics, 0 or less when unknown
 */
public record TableRead(String name, TableReference table, List<String> columns, String filter, String keyColumn,
        int parts, long rows) implements Source {

    /** Checks the components. */
    public TableRead {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(table, "table");
        columns = columns == null ? List.of() : List.copyOf(columns);
        if (parts < 0) {
            throw new IllegalArgumentException("parts must not be negative");
        }
    }

    /** All columns and rows of {@code table}, under its name. */
    public static TableRead of(TableReference table) {
        return new TableRead(table.name(), table, List.of(), null, null, 0, 0);
    }

    /** The same read under another name. */
    public TableRead named(String name) {
        return new TableRead(name, table, columns, filter, keyColumn, parts, rows);
    }

    /** The same read of these columns only. */
    public TableRead columns(String... columns) {
        return new TableRead(name, table, List.of(columns), filter, keyColumn, parts, rows);
    }

    /** The same read of the rows that meet {@code condition}. */
    public TableRead filter(String condition) {
        return new TableRead(name, table, columns, condition, keyColumn, parts, rows);
    }

    /** The same read, cut by ranges of {@code column} where the database has no storage ranges. */
    public TableRead keyColumn(String column) {
        return new TableRead(name, table, columns, filter, column, parts, rows);
    }

    /** The same read in {@code parts} parts. */
    public TableRead parts(int parts) {
        return new TableRead(name, table, columns, filter, keyColumn, parts, rows);
    }

    /** The same read of a table that holds about {@code rows} rows. */
    public TableRead rows(long rows) {
        return new TableRead(name, table, columns, filter, keyColumn, parts, rows);
    }
}

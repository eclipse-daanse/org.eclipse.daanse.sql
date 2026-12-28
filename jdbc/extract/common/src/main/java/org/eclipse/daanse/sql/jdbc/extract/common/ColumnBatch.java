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

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Rows of one part, stored by column: a column of a primitive kind in a primitive array, every other column in an
 * object array of its Java form (see {@link ColumnKind}), each with a mark per row for null. A sink reads the values
 * with the getter of the column's kind, or as objects through {@link #getObject(int, int)} and {@link #row(int)}.
 *
 * <p>
 * A batch handed to a sink is not changed afterwards; the sink may keep it.
 */
public final class ColumnBatch {

    private final Columns columns;
    private final Object[] values;
    private final boolean[][] nulls;
    private final int offset;
    private final int capacity;
    private int rows;

    /** An empty batch with room for {@code capacity} rows, filled by the extract. */
    ColumnBatch(Columns columns, int capacity) {
        this.columns = Objects.requireNonNull(columns, "columns");
        this.values = new Object[columns.size()];
        this.nulls = new boolean[columns.size()][capacity];
        for (int c = 0; c < columns.size(); c++) {
            values[c] = switch (columns.get(c).kind()) {
                case LONG -> new long[capacity];
                case INT -> new int[capacity];
                case DOUBLE -> new double[capacity];
                case FLOAT -> new float[capacity];
                case BOOLEAN -> new boolean[capacity];
                default -> new Object[capacity];
            };
        }
        this.offset = 0;
        this.capacity = capacity;
    }

    private ColumnBatch(ColumnBatch of, int from, int to) {
        this.columns = of.columns;
        this.values = of.values;
        this.nulls = of.nulls;
        this.offset = of.offset + from;
        this.rows = to - from;
        this.capacity = rows;
    }

    /**
     * A batch of {@code rows}, each value in the Java form of its column's kind or {@code null}; for tests and for
     * producers that have rows already.
     */
    public static ColumnBatch of(Columns columns, List<Object[]> rows) {
        ColumnBatch batch = new ColumnBatch(columns, rows.size());
        for (Object[] row : rows) {
            int r = batch.rows;
            for (int c = 0; c < columns.size(); c++) {
                Object v = row[c];
                if (v == null) {
                    batch.setNull(c, r);
                    continue;
                }
                switch (columns.get(c).kind()) {
                    case LONG -> batch.setLong(c, r, ((Number) v).longValue());
                    case INT -> batch.setInt(c, r, ((Number) v).intValue());
                    case DOUBLE -> batch.setDouble(c, r, ((Number) v).doubleValue());
                    case FLOAT -> batch.setFloat(c, r, ((Number) v).floatValue());
                    case BOOLEAN -> batch.setBoolean(c, r, (Boolean) v);
                    default -> batch.setObject(c, r, v);
                }
            }
            batch.added();
        }
        return batch;
    }

    /** The columns of the batch. */
    public Columns columns() {
        return columns;
    }

    /** The rows of this batch. */
    public int rows() {
        return rows;
    }

    /** The rows {@code from} (inclusive) to {@code to} (exclusive) of this batch, sharing its values. */
    public ColumnBatch slice(int from, int to) {
        if (from < 0 || to > rows || from > to) {
            throw new IndexOutOfBoundsException("slice " + from + ".." + to + " of " + rows + " rows");
        }
        return new ColumnBatch(this, from, to);
    }

    /** Whether the value of {@code column} at {@code row} is null. */
    public boolean isNull(int column, int row) {
        return nulls[column][offset + row];
    }

    /** A value of a {@link ColumnKind#LONG} column; 0 where it is null. */
    public long getLong(int column, int row) {
        return ((long[]) values[column])[offset + row];
    }

    /** A value of an {@link ColumnKind#INT} column; 0 where it is null. */
    public int getInt(int column, int row) {
        return ((int[]) values[column])[offset + row];
    }

    /** A value of a {@link ColumnKind#DOUBLE} column; 0 where it is null. */
    public double getDouble(int column, int row) {
        return ((double[]) values[column])[offset + row];
    }

    /** A value of a {@link ColumnKind#FLOAT} column; 0 where it is null. */
    public float getFloat(int column, int row) {
        return ((float[]) values[column])[offset + row];
    }

    /** A value of a {@link ColumnKind#BOOLEAN} column; false where it is null. */
    public boolean getBoolean(int column, int row) {
        return ((boolean[]) values[column])[offset + row];
    }

    /** A value of any column as an object, primitive kinds boxed, or {@code null}. */
    public Object getObject(int column, int row) {
        int at = offset + row;
        if (nulls[column][at]) {
            return null;
        }
        return switch (columns.get(column).kind()) {
            case LONG -> ((long[]) values[column])[at];
            case INT -> ((int[]) values[column])[at];
            case DOUBLE -> ((double[]) values[column])[at];
            case FLOAT -> ((float[]) values[column])[at];
            case BOOLEAN -> ((boolean[]) values[column])[at];
            default -> ((Object[]) values[column])[at];
        };
    }

    /** One row as objects, in the order of the columns. */
    public Object[] row(int row) {
        Object[] out = new Object[columns.size()];
        for (int c = 0; c < out.length; c++) {
            out[c] = getObject(c, row);
        }
        return out;
    }

    /** Every row as objects; for simple sinks. */
    public List<Object[]> asRows() {
        List<Object[]> out = new ArrayList<>(rows);
        for (int r = 0; r < rows; r++) {
            out.add(row(r));
        }
        return out;
    }

    void setNull(int column, int row) {
        nulls[column][offset + row] = true;
    }

    void setLong(int column, int row, long value) {
        ((long[]) values[column])[offset + row] = value;
    }

    void setInt(int column, int row, int value) {
        ((int[]) values[column])[offset + row] = value;
    }

    void setDouble(int column, int row, double value) {
        ((double[]) values[column])[offset + row] = value;
    }

    void setFloat(int column, int row, float value) {
        ((float[]) values[column])[offset + row] = value;
    }

    void setBoolean(int column, int row, boolean value) {
        ((boolean[]) values[column])[offset + row] = value;
    }

    /** An object value, or null. */
    void setObject(int column, int row, Object value) {
        if (value == null) {
            setNull(column, row);
        } else {
            ((Object[]) values[column])[offset + row] = value;
        }
    }

    /** The row just filled belongs to the batch. */
    void added() {
        rows++;
    }

    /** Whether the batch has no room for another row. */
    boolean full() {
        return rows == capacity;
    }
}

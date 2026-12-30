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

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/**
 * Reads one column of the current row with the getter of its kind, chosen once from the metadata: primitive kinds
 * without boxing, dates and times in their {@code java.time} form. Where the driver cannot give that form, the reader
 * falls back once, for the rest of the part, to the {@code java.sql} getter and converts.
 */
final class ColumnReader {

    /** The most digits a whole number has that every {@code long} holds. */
    static final int LONG_DIGITS = 18;

    private final ColumnKind kind;
    private final boolean wholeLong;
    private final boolean wholeLongOrDecimal;
    private boolean typed = true;

    /**
     * A decimal column without a fraction and with at most {@value #LONG_DIGITS} digits is read as a {@code long}: a
     * driver decodes it far cheaper than into a {@link java.math.BigDecimal} of its own.
     */
    ColumnReader(Column column, boolean longOverflowThrows) {
        this.kind = column.kind();
        boolean whole = column.kind() == ColumnKind.DECIMAL && column.scale() == 0;
        this.wholeLong = whole && column.precision() >= 1 && column.precision() <= LONG_DIGITS;
        this.wholeLongOrDecimal = whole && longOverflowThrows && column.precision() == LONG_DIGITS + 1;
    }

    /**
     * The readers of {@code columns}; where {@code longOverflowThrows}, a whole number of 19 digits is read as a long
     * and, where it does not fit one, as a decimal.
     */
    static ColumnReader[] of(Columns columns, boolean longOverflowThrows) {
        ColumnReader[] readers = new ColumnReader[columns.size()];
        for (int c = 0; c < readers.length; c++) {
            readers[c] = new ColumnReader(columns.get(c), longOverflowThrows);
        }
        return readers;
    }

    /** Reads column {@code index} (from 1) of the current row of {@code rs} into {@code column} of row {@code row}. */
    void read(ResultSet rs, int index, ColumnBatch batch, int column, int row) throws SQLException {
        switch (kind) {
            case LONG -> {
                long v = rs.getLong(index);
                if (rs.wasNull()) {
                    batch.setNull(column, row);
                } else {
                    batch.setLong(column, row, v);
                }
            }
            case INT -> {
                int v = rs.getInt(index);
                if (rs.wasNull()) {
                    batch.setNull(column, row);
                } else {
                    batch.setInt(column, row, v);
                }
            }
            case DOUBLE -> {
                double v = rs.getDouble(index);
                if (rs.wasNull()) {
                    batch.setNull(column, row);
                } else {
                    batch.setDouble(column, row, v);
                }
            }
            case FLOAT -> {
                float v = rs.getFloat(index);
                if (rs.wasNull()) {
                    batch.setNull(column, row);
                } else {
                    batch.setFloat(column, row, v);
                }
            }
            case BOOLEAN -> {
                boolean v = rs.getBoolean(index);
                if (rs.wasNull()) {
                    batch.setNull(column, row);
                } else {
                    batch.setBoolean(column, row, v);
                }
            }
            case DECIMAL -> {
                if (wholeLong) {
                    long v = rs.getLong(index);
                    batch.setObject(column, row, rs.wasNull() ? null : BigDecimal.valueOf(v));
                } else if (wholeLongOrDecimal) {
                    batch.setObject(column, row, longOrDecimal(rs, index));
                } else {
                    batch.setObject(column, row, rs.getBigDecimal(index));
                }
            }
            case DATE -> batch.setObject(column, row, date(rs, index));
            case TIME -> batch.setObject(column, row, time(rs, index));
            case TIMESTAMP -> batch.setObject(column, row, timestamp(rs, index));
            case TIMESTAMP_TZ -> batch.setObject(column, row, instant(rs, index));
            case BINARY -> batch.setObject(column, row, rs.getBytes(index));
            case TEXT -> batch.setObject(column, row, rs.getString(index));
        }
    }

    /** A whole number as a long where it fits one, else exactly; the driver throws where it does not fit. */
    private static BigDecimal longOrDecimal(ResultSet rs, int index) throws SQLException {
        long v;
        try {
            v = rs.getLong(index);
        } catch (SQLException tooLarge) {
            return rs.getBigDecimal(index);
        }
        return rs.wasNull() ? null : BigDecimal.valueOf(v);
    }

    private LocalDate date(ResultSet rs, int index) throws SQLException {
        if (typed) {
            try {
                return rs.getObject(index, LocalDate.class);
            } catch (SQLException | RuntimeException e) {
                typed = false;
            }
        }
        Date d = rs.getDate(index);
        return d == null ? null : d.toLocalDate();
    }

    private LocalTime time(ResultSet rs, int index) throws SQLException {
        if (typed) {
            try {
                return rs.getObject(index, LocalTime.class);
            } catch (SQLException | RuntimeException e) {
                typed = false;
            }
        }
        Time t = rs.getTime(index);
        return t == null ? null : t.toLocalTime();
    }

    private LocalDateTime timestamp(ResultSet rs, int index) throws SQLException {
        if (typed) {
            try {
                return rs.getObject(index, LocalDateTime.class);
            } catch (SQLException | RuntimeException e) {
                typed = false;
            }
        }
        Timestamp t = rs.getTimestamp(index);
        return t == null ? null : t.toLocalDateTime();
    }

    private OffsetDateTime instant(ResultSet rs, int index) throws SQLException {
        if (typed) {
            try {
                return rs.getObject(index, OffsetDateTime.class);
            } catch (SQLException | RuntimeException e) {
                typed = false;
            }
        }
        Timestamp t = rs.getTimestamp(index);
        return t == null ? null : t.toInstant().atOffset(ZoneOffset.UTC);
    }
}

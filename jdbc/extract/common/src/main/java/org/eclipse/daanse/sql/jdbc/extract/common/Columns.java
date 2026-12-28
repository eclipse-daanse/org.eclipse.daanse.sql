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

import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The columns of a part, in the order of the statement. {@link #of(ResultSetMetaData)} finds the kind of each from
 * the JDBC type, and for a type the driver names only by its own number, from the Java class it reads the value as.
 * A time or timestamp whose type name carries a zone ({@code ... WITH TIME ZONE}, {@code timestamptz}) keeps it, even
 * where the driver reports the plain JDBC type.
 *
 * @param list the columns
 */
public record Columns(List<Column> list) {

    /** Checks the components. */
    public Columns {
        list = List.copyOf(list);
    }

    /** The number of columns. */
    public int size() {
        return list.size();
    }

    /** The column at {@code index}, from 0. */
    public Column get(int index) {
        return list.get(index);
    }

    /** The columns of a result set. */
    public static Columns of(ResultSetMetaData md) throws SQLException {
        List<Column> columns = new ArrayList<>();
        for (int i = 1; i <= md.getColumnCount(); i++) {
            String name = md.getColumnLabel(i);
            int type = md.getColumnType(i);
            columns.add(switch (type) {
                case Types.BIGINT -> Column.of(name, ColumnKind.LONG);
                case Types.INTEGER, Types.SMALLINT, Types.TINYINT -> Column.of(name, ColumnKind.INT);
                // a bit string of more than one bit is no truth value
                case Types.BOOLEAN -> Column.of(name, ColumnKind.BOOLEAN);
                case Types.BIT -> Column.of(name, md.getPrecision(i) <= 1 ? ColumnKind.BOOLEAN : ColumnKind.TEXT);
                // FLOAT is a double in JDBC; a driver that reads it as a Float means 32 bits
                case Types.DOUBLE, Types.FLOAT -> Column.of(name,
                        "java.lang.Float".equals(md.getColumnClassName(i)) ? ColumnKind.FLOAT : ColumnKind.DOUBLE);
                case Types.REAL -> Column.of(name, ColumnKind.FLOAT);
                case Types.NUMERIC, Types.DECIMAL -> decimal(name, md.getPrecision(i), md.getScale(i));
                case Types.DATE -> Column.of(name, ColumnKind.DATE);
                case Types.TIME -> Column.of(name, zoned(md.getColumnTypeName(i)) ? ColumnKind.TEXT : ColumnKind.TIME);
                case Types.TIMESTAMP -> Column.of(name,
                        zoned(md.getColumnTypeName(i)) ? ColumnKind.TIMESTAMP_TZ : ColumnKind.TIMESTAMP);
                case Types.TIMESTAMP_WITH_TIMEZONE -> Column.of(name, ColumnKind.TIMESTAMP_TZ);
                case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB -> Column.of(name, ColumnKind.BINARY);
                case Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR, Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR,
                        Types.CLOB, Types.NCLOB, Types.TIME_WITH_TIMEZONE -> Column.of(name, ColumnKind.TEXT);
                default -> byClass(name, md.getColumnClassName(i), md.getColumnTypeName(i));
            });
        }
        return new Columns(columns);
    }

    private static Column decimal(String name, int precision, int scale) {
        return precision >= 1 && precision <= 38 && scale >= 0 && scale <= precision
                ? new Column(name, ColumnKind.DECIMAL, precision, scale)
                : new Column(name, ColumnKind.DECIMAL, 0, 0);
    }

    /** Whether a time type name carries a zone. */
    private static boolean zoned(String typeName) {
        if (typeName == null) {
            return false;
        }
        String type = typeName.toUpperCase(Locale.ROOT);
        return type.contains("TIME ZONE") || type.endsWith("TZ");
    }

    /** A type the driver names by its own number: the kind of the Java class it reads the value as. */
    private static Column byClass(String name, String className, String typeName) {
        if (zoned(typeName) && typeName.toUpperCase(Locale.ROOT).startsWith("TIMESTAMP")) {
            return Column.of(name, ColumnKind.TIMESTAMP_TZ);
        }
        if (className == null) {
            return Column.of(name, ColumnKind.TEXT);
        }
        return switch (className) {
            case "java.lang.Long" -> Column.of(name, ColumnKind.LONG);
            case "java.lang.Integer", "java.lang.Short", "java.lang.Byte" -> Column.of(name, ColumnKind.INT);
            case "java.lang.Double" -> Column.of(name, ColumnKind.DOUBLE);
            case "java.lang.Float" -> Column.of(name, ColumnKind.FLOAT);
            case "java.lang.Boolean" -> Column.of(name, ColumnKind.BOOLEAN);
            case "java.math.BigDecimal", "java.math.BigInteger" -> new Column(name, ColumnKind.DECIMAL, 0, 0);
            case "java.time.LocalDate", "java.sql.Date" -> Column.of(name, ColumnKind.DATE);
            case "java.time.LocalDateTime", "java.sql.Timestamp" -> Column.of(name, ColumnKind.TIMESTAMP);
            case "java.time.OffsetDateTime" -> Column.of(name, ColumnKind.TIMESTAMP_TZ);
            case "[B" -> Column.of(name, ColumnKind.BINARY);
            default -> Column.of(name, ColumnKind.TEXT);
        };
    }
}

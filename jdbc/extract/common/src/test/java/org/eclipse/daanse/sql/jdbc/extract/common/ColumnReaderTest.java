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

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class ColumnReaderTest {

    /** A result set of one column whose value is {@code value}; it records the getters asked. */
    private static ResultSet resultSet(BigDecimal value, List<String> asked) {
        boolean[] lastNull = new boolean[1];
        return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] { ResultSet.class },
                (p, m, a) -> switch (m.getName()) {
                case "getLong" -> {
                    asked.add("getLong");
                    lastNull[0] = value == null;
                    if (value != null && value.toBigInteger().bitLength() > 63) {
                        // as the Oracle and PostgreSQL drivers do where a number does not fit a long
                        throw new SQLException("Numeric overflow");
                    }
                    yield value == null ? 0L : value.longValueExact();
                }
                case "getBigDecimal" -> {
                    asked.add("getBigDecimal");
                    lastNull[0] = value == null;
                    yield value;
                }
                case "wasNull" -> lastNull[0];
                default -> throw new UnsupportedOperationException(m.getName());
                });
    }

    private static Object read(Column column, BigDecimal value, List<String> asked) throws Exception {
        return read(column, value, asked, false);
    }

    private static Object read(Column column, BigDecimal value, List<String> asked, boolean longOverflowThrows)
            throws Exception {
        Columns columns = new Columns(List.of(column));
        ColumnBatch batch = new ColumnBatch(columns, 1);
        ColumnReader.of(columns, longOverflowThrows)[0].read(resultSet(value, asked), 1, batch, 0, 0);
        return batch.getObject(0, 0);
    }

    /** A whole decimal of up to 18 digits is read as a long and keeps its value; a null stays null. */
    @Test
    void aWholeDecimalOfUpTo18DigitsIsReadAsALong() throws Exception {
        List<String> asked = new ArrayList<>();

        assertThat(read(new Column("k", ColumnKind.DECIMAL, 10, 0), new BigDecimal("4711"), asked))
                .isEqualTo(new BigDecimal("4711"));
        assertThat(read(new Column("k", ColumnKind.DECIMAL, 18, 0), new BigDecimal("999999999999999999"), asked))
                .isEqualTo(new BigDecimal("999999999999999999"));
        assertThat(read(new Column("k", ColumnKind.DECIMAL, 10, 0), null, asked)).isNull();
        assertThat(asked).containsOnly("getLong");
    }

    /** More digits, a fraction or an unknown precision keep the exact way. */
    @Test
    void otherDecimalsAreReadExactly() throws Exception {
        List<String> asked = new ArrayList<>();

        assertThat(read(new Column("id", ColumnKind.DECIMAL, 19, 0), new BigDecimal("9999999999999999999"), asked))
                .isEqualTo(new BigDecimal("9999999999999999999"));
        assertThat(read(new Column("amount", ColumnKind.DECIMAL, 18, 4), new BigDecimal("12.5000"), asked))
                .isEqualTo(new BigDecimal("12.5000"));
        assertThat(read(new Column("n", ColumnKind.DECIMAL, 0, 0), new BigDecimal("3"), asked))
                .isEqualTo(new BigDecimal("3"));
        assertThat(asked).containsOnly("getBigDecimal");
    }

    /**
     * Where the driver throws on an overflow, a whole number of 19 digits is read as a long, and exactly where it does
     * not fit one; elsewhere it is read exactly, as a driver that wraps would give a wrong long.
     */
    @Test
    void nineteenDigitsAreReadAsALongOnlyWhereTheDriverThrowsOnAnOverflow() throws Exception {
        Column id = new Column("id", ColumnKind.DECIMAL, 19, 0);
        List<String> asked = new ArrayList<>();

        assertThat(read(id, new BigDecimal("4711"), asked, true)).isEqualTo(new BigDecimal("4711"));
        assertThat(asked).containsExactly("getLong");

        asked.clear();
        assertThat(read(id, new BigDecimal("9999999999999999999"), asked, true))
                .isEqualTo(new BigDecimal("9999999999999999999"));
        assertThat(asked).containsExactly("getLong", "getBigDecimal");

        asked.clear();
        assertThat(read(id, new BigDecimal("4711"), asked, false)).isEqualTo(new BigDecimal("4711"));
        assertThat(asked).containsExactly("getBigDecimal");
    }
}

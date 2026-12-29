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
package org.eclipse.daanse.sql.jdbc.extract.into.arrow;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.apache.arrow.memory.BufferAllocator;
import org.apache.arrow.memory.RootAllocator;
import org.apache.arrow.vector.VectorSchemaRoot;
import org.eclipse.daanse.sql.jdbc.extract.common.Column;
import org.eclipse.daanse.sql.jdbc.extract.common.ColumnBatch;
import org.eclipse.daanse.sql.jdbc.extract.common.ColumnKind;
import org.eclipse.daanse.sql.jdbc.extract.common.Columns;
import org.junit.jupiter.api.Test;

class ArrowColumnsTest {

    private static final Columns COLUMNS = new Columns(List.of(Column.of("id", ColumnKind.LONG),
            Column.of("count", ColumnKind.INT), Column.of("ratio", ColumnKind.DOUBLE), Column.of("share", ColumnKind.FLOAT),
            Column.of("open", ColumnKind.BOOLEAN), new Column("amount", ColumnKind.DECIMAL, 12, 2),
            new Column("huge", ColumnKind.DECIMAL, 30, 4), new Column("loose", ColumnKind.DECIMAL, 0, 0),
            Column.of("day", ColumnKind.DATE), Column.of("at", ColumnKind.TIME), Column.of("seen", ColumnKind.TIMESTAMP),
            Column.of("stamped", ColumnKind.TIMESTAMP_TZ), Column.of("raw", ColumnKind.BINARY),
            Column.of("name", ColumnKind.TEXT)));

    private static Object[] values(int i) {
        return new Object[] { 10L + i, 20 + i, 1.5 + i, 2.5f + i, i % 2 == 0, new BigDecimal("123.45").add(BigDecimal.valueOf(i)),
                new BigDecimal("12345678901234567890.1234"), new BigDecimal("0.000001"), LocalDate.of(2026, 11, 1 + i),
                LocalTime.of(12, 30, 15, 123_456_000), LocalDateTime.of(2026, 11, 29, 8, i, 0, 500_000_000),
                OffsetDateTime.of(2026, 11, 29, 9, 0, 0, 0, ZoneOffset.ofHours(1)), new byte[] { 1, 2, (byte) i },
                "Jena " + "ä".repeat(i) };
    }

    /** Every kind gives back its values, and a null stays null in every column, also after a batch filled before. */
    @Test
    void everyKindAndEveryNullComesBack() {
        ArrowColumns arrow = ArrowColumns.of(COLUMNS);
        try (BufferAllocator allocator = new RootAllocator();
                VectorSchemaRoot root = VectorSchemaRoot.create(arrow.schema(), allocator)) {
            for (int round = 0; round < 2; round++) {
                List<Object[]> rows = new ArrayList<>();
                for (int i = 0; i < 3 + round; i++) {
                    rows.add(values(i));
                }
                rows.add(new Object[COLUMNS.list().size()]);

                arrow.fill(root, ColumnBatch.of(COLUMNS, rows));

                assertThat(root.getRowCount()).isEqualTo(rows.size());
                for (int c = 0; c < COLUMNS.list().size(); c++) {
                    assertThat(root.getVector(c).isNull(rows.size() - 1)).as("null in %s", COLUMNS.list().get(c).name())
                            .isTrue();
                }
                for (int i = 0; i < rows.size() - 1; i++) {
                    Object[] want = rows.get(i);
                    assertThat(root.getVector("id").getObject(i)).isEqualTo(want[0]);
                    assertThat(root.getVector("count").getObject(i)).isEqualTo(want[1]);
                    assertThat(root.getVector("ratio").getObject(i)).isEqualTo(want[2]);
                    assertThat(root.getVector("share").getObject(i)).isEqualTo(want[3]);
                    assertThat(root.getVector("open").getObject(i)).isEqualTo(want[4]);
                    assertThat((BigDecimal) root.getVector("amount").getObject(i)).as("a decimal of 12 digits")
                            .isEqualByComparingTo((BigDecimal) want[5]);
                    assertThat((BigDecimal) root.getVector("huge").getObject(i)).as("a decimal of 30 digits")
                            .isEqualByComparingTo((BigDecimal) want[6]);
                    assertThat(root.getVector("loose").getObject(i).toString()).isEqualTo("0.000001");
                    assertThat(root.getVector("day").getObject(i)).isEqualTo((int) ((LocalDate) want[8]).toEpochDay());
                    assertThat(root.getVector("at").getObject(i)).isEqualTo(((LocalTime) want[9]).toNanoOfDay() / 1000);
                    assertThat(root.getVector("seen").getObject(i)).isEqualTo(want[10]);
                    assertThat(root.getVector("stamped").getObject(i)).isEqualTo(Long.valueOf(
                            ((OffsetDateTime) want[11]).toInstant().toEpochMilli() * 1000));
                    assertThat((byte[]) root.getVector("raw").getObject(i)).isEqualTo(want[12]);
                    assertThat(root.getVector("name").getObject(i).toString()).isEqualTo(want[13]);
                }
            }
        }
    }

    /** An empty batch fills an empty root. */
    @Test
    void anEmptyBatchFillsNoRow() {
        ArrowColumns arrow = ArrowColumns.of(COLUMNS);
        try (BufferAllocator allocator = new RootAllocator();
                VectorSchemaRoot root = VectorSchemaRoot.create(arrow.schema(), allocator)) {
            arrow.fill(root, ColumnBatch.of(COLUMNS, List.of()));

            assertThat(root.getRowCount()).isZero();
        }
    }
}

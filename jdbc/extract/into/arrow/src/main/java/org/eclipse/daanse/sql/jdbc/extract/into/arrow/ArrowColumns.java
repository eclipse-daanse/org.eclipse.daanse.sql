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

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import org.apache.arrow.vector.BaseFixedWidthVector;
import org.apache.arrow.vector.BaseVariableWidthVector;
import org.apache.arrow.vector.BigIntVector;
import org.apache.arrow.vector.BitVector;
import org.apache.arrow.vector.DateDayVector;
import org.apache.arrow.vector.DecimalVector;
import org.apache.arrow.vector.FieldVector;
import org.apache.arrow.vector.Float4Vector;
import org.apache.arrow.vector.Float8Vector;
import org.apache.arrow.vector.IntVector;
import org.apache.arrow.vector.TimeMicroVector;
import org.apache.arrow.vector.TimeStampMicroTZVector;
import org.apache.arrow.vector.TimeStampMicroVector;
import org.apache.arrow.vector.VarBinaryVector;
import org.apache.arrow.vector.VarCharVector;
import org.apache.arrow.vector.VectorSchemaRoot;
import org.apache.arrow.vector.types.DateUnit;
import org.apache.arrow.vector.types.FloatingPointPrecision;
import org.apache.arrow.vector.types.TimeUnit;
import org.apache.arrow.vector.types.pojo.ArrowType;
import org.apache.arrow.vector.types.pojo.Field;
import org.apache.arrow.vector.types.pojo.Schema;
import org.eclipse.daanse.sql.jdbc.extract.common.Column;
import org.eclipse.daanse.sql.jdbc.extract.common.ColumnBatch;
import org.eclipse.daanse.sql.jdbc.extract.common.Columns;

/**
 * The Arrow form of the columns of a part, and how a {@link ColumnBatch} goes into Arrow vectors: primitive kinds
 * without boxing, a decimal without a declared precision as text that keeps every digit, a point in time in UTC.
 */
public final class ArrowColumns {

    /** Allocates a column's vector for a batch and copies the column into it. */
    @FunctionalInterface
    public interface Setter {
        /**
         * Allocates {@code vector} for {@code rows} values and copies the first {@code rows} values of {@code column}
         * of {@code batch} into it, every row set, as a value or as null.
         */
        void set(FieldVector vector, ColumnBatch batch, int column, int rows);
    }

    private final Schema schema;
    private final List<Setter> setters;

    private ArrowColumns(Schema schema, List<Setter> setters) {
        this.schema = schema;
        this.setters = setters;
    }

    /** The Arrow schema of the columns. */
    public Schema schema() {
        return schema;
    }

    /**
     * The Arrow form of {@code columns}. Each vector is allocated once per batch for its rows (a text or binary column
     * for the bytes of its values) and filled without a capacity check per value; a decimal of at most 18 digits is
     * written as its unscaled long.
     */
    public static ArrowColumns of(Columns columns) {
        List<Field> fields = new ArrayList<>();
        List<Setter> setters = new ArrayList<>();
        for (Column column : columns.list()) {
            String name = column.name();
            switch (column.kind()) {
                case LONG -> add(fields, setters, name, new ArrowType.Int(64, true), (v, b, c, r) -> {
                    BigIntVector x = (BigIntVector) v;
                    x.allocateNew(r);
                    for (int i = 0; i < r; i++) {
                        if (b.isNull(c, i)) {
                            x.setNull(i);
                        } else {
                            x.set(i, b.getLong(c, i));
                        }
                    }
                });
                case INT -> add(fields, setters, name, new ArrowType.Int(32, true), (v, b, c, r) -> {
                    IntVector x = (IntVector) v;
                    x.allocateNew(r);
                    for (int i = 0; i < r; i++) {
                        if (b.isNull(c, i)) {
                            x.setNull(i);
                        } else {
                            x.set(i, b.getInt(c, i));
                        }
                    }
                });
                case DOUBLE -> add(fields, setters, name, new ArrowType.FloatingPoint(FloatingPointPrecision.DOUBLE),
                        (v, b, c, r) -> {
                            Float8Vector x = (Float8Vector) v;
                            x.allocateNew(r);
                            for (int i = 0; i < r; i++) {
                                if (b.isNull(c, i)) {
                                    x.setNull(i);
                                } else {
                                    x.set(i, b.getDouble(c, i));
                                }
                            }
                        });
                case FLOAT -> add(fields, setters, name, new ArrowType.FloatingPoint(FloatingPointPrecision.SINGLE),
                        (v, b, c, r) -> {
                            Float4Vector x = (Float4Vector) v;
                            x.allocateNew(r);
                            for (int i = 0; i < r; i++) {
                                if (b.isNull(c, i)) {
                                    x.setNull(i);
                                } else {
                                    x.set(i, b.getFloat(c, i));
                                }
                            }
                        });
                case BOOLEAN -> add(fields, setters, name, ArrowType.Bool.INSTANCE, (v, b, c, r) -> {
                    BitVector x = (BitVector) v;
                    x.allocateNew(r);
                    for (int i = 0; i < r; i++) {
                        if (b.isNull(c, i)) {
                            x.setNull(i);
                        } else {
                            x.set(i, b.getBoolean(c, i) ? 1 : 0);
                        }
                    }
                });
                case DECIMAL -> {
                    int precision = column.precision(), scale = column.scale();
                    if (precision > 0 && precision <= MAX_LONG_DIGITS) {
                        add(fields, setters, name, new ArrowType.Decimal(precision, scale, 128),
                                fixed((v, i, x) -> ((DecimalVector) v).set(i, unscaled((BigDecimal) x, scale))));
                    } else if (precision > 0) {
                        add(fields, setters, name, new ArrowType.Decimal(precision, scale, 128), fixed((v, i,
                                x) -> ((DecimalVector) v).set(i, ((BigDecimal) x).setScale(scale, RoundingMode.HALF_UP))));
                    } else {
                        // a decimal without a declared precision keeps every digit as text
                        add(fields, setters, name, ArrowType.Utf8.INSTANCE,
                                bytes(x -> ((BigDecimal) x).toPlainString().getBytes(StandardCharsets.UTF_8)));
                    }
                }
                case DATE -> add(fields, setters, name, new ArrowType.Date(DateUnit.DAY),
                        fixed((v, i, x) -> ((DateDayVector) v).set(i, (int) ((LocalDate) x).toEpochDay())));
                case TIME -> add(fields, setters, name, new ArrowType.Time(TimeUnit.MICROSECOND, 64),
                        fixed((v, i, x) -> ((TimeMicroVector) v).set(i, ((LocalTime) x).toNanoOfDay() / 1000)));
                case TIMESTAMP -> add(fields, setters, name, new ArrowType.Timestamp(TimeUnit.MICROSECOND, null),
                        fixed((v, i, x) -> ((TimeStampMicroVector) v).set(i, micros((LocalDateTime) x))));
                case TIMESTAMP_TZ -> add(fields, setters, name, new ArrowType.Timestamp(TimeUnit.MICROSECOND, "UTC"),
                        fixed((v, i, x) -> ((TimeStampMicroTZVector) v).set(i, micros(
                                ((OffsetDateTime) x).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime()))));
                case BINARY -> add(fields, setters, name, ArrowType.Binary.INSTANCE, bytes(x -> (byte[]) x));
                case TEXT -> add(fields, setters, name, ArrowType.Utf8.INSTANCE,
                        bytes(x -> ((String) x).getBytes(StandardCharsets.UTF_8)));
            }
        }
        return new ArrowColumns(new Schema(fields), setters);
    }

    /** Fills {@code root}, made for the schema, with the rows of {@code batch}; each vector is allocated anew. */
    public void fill(VectorSchemaRoot root, ColumnBatch batch) {
        List<FieldVector> vectors = root.getFieldVectors();
        int rows = batch.rows();
        for (int c = 0; c < vectors.size(); c++) {
            setters.get(c).set(vectors.get(c), batch, c, rows);
        }
        root.setRowCount(rows);
    }

    /** The most digits a long holds whole. */
    private static final int MAX_LONG_DIGITS = 18;

    @FunctionalInterface
    private interface ObjectSetter {
        void set(FieldVector vector, int row, Object value);
    }

    /** A setter of a fixed-width column held as objects. */
    private static Setter fixed(ObjectSetter setter) {
        return (v, b, c, r) -> {
            BaseFixedWidthVector x = (BaseFixedWidthVector) v;
            x.allocateNew(r);
            for (int i = 0; i < r; i++) {
                Object value = b.getObject(c, i);
                if (value == null) {
                    x.setNull(i);
                } else {
                    setter.set(x, i, value);
                }
            }
        };
    }

    /** A setter of a variable-width column: the values are encoded first, so the vector is allocated once. */
    private static Setter bytes(Function<Object, byte[]> encode) {
        return (v, b, c, r) -> {
            BaseVariableWidthVector x = (BaseVariableWidthVector) v;
            byte[][] values = new byte[r][];
            long total = 0;
            for (int i = 0; i < r; i++) {
                Object value = b.getObject(c, i);
                if (value != null) {
                    values[i] = encode.apply(value);
                    total += values[i].length;
                }
            }
            x.allocateNew(Math.max(1, total), Math.max(1, r));
            for (int i = 0; i < r; i++) {
                if (values[i] == null) {
                    x.setNull(i);
                } else {
                    x.set(i, values[i]);
                }
            }
        };
    }

    /** The unscaled value of {@code value} at {@code scale}, for a precision of at most 18 digits. */
    private static long unscaled(BigDecimal value, int scale) {
        return value.setScale(scale, RoundingMode.HALF_UP).movePointRight(scale).longValueExact();
    }

    private static void add(List<Field> fields, List<Setter> setters, String name, ArrowType type, Setter setter) {
        fields.add(Field.nullable(name, type));
        setters.add(setter);
    }

    private static long micros(LocalDateTime t) {
        return t.toEpochSecond(ZoneOffset.UTC) * 1_000_000L + t.getNano() / 1_000;
    }
}

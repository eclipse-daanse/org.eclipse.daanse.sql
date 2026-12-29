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
package org.eclipse.daanse.sql.jdbc.extract.into.csv;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.UnaryOperator;
import java.util.zip.GZIPOutputStream;

import de.siegmar.fastcsv.writer.CsvWriter;
import de.siegmar.fastcsv.writer.LineDelimiter;
import de.siegmar.fastcsv.writer.QuoteStrategies;
import org.eclipse.daanse.sql.jdbc.extract.common.BatchSink;
import org.eclipse.daanse.sql.jdbc.extract.common.Column;
import org.eclipse.daanse.sql.jdbc.extract.common.ColumnBatch;
import org.eclipse.daanse.sql.jdbc.extract.common.Columns;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractPlanner;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractProfile;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractTarget;
import org.eclipse.daanse.sql.jdbc.extract.into.common.FileSizing;
import org.eclipse.daanse.sql.jdbc.extract.into.common.RollingFiles;

/**
 * CSV files as the target of an extract, written with FastCSV: one folder per source, rolling files per part, each
 * handed on as soon as it is complete, compressed with gzip on request. The characters of the file come from a
 * {@link CsvFormat}, the text of each kind of value from {@link CsvValues}, and a column may have a
 * {@link ColumnFormatter} of its own.
 *
 * <pre>{@code
 * CsvTarget.at(dir)
 *     .format(f -> f.fieldSeparator(';').lineDelimiter(LineDelimiter.CRLF).nullText("NULL"))
 *     .values(v -> v.date("dd.MM.yyyy").decimalSeparator(',').trueText("ja").falseText("nein"))
 *     .column("amount", (column, value) -> money.format(value))
 *     .fileRows(5_000_000).gzip(true);
 * }</pre>
 */
public final class CsvTarget implements ExtractTarget {

    /** Measured for the default sizing: a CSV row takes about one and a half times its bytes in the database. */
    private static final double TEXT_PER_ROW = 1.5;
    private static final double GZIP_PER_ROW = 0.3;

    private final Path dir;
    private CsvFormat format = CsvFormat.defaults();
    private CsvValues values = CsvValues.defaults();
    private final Map<String, ColumnFormatter> columnFormatters = new HashMap<>();
    private long fileRows;
    private long targetFileBytes = 256L << 20;
    private boolean gzip;
    private RollingFiles.Complete onFile = f -> {
    };
    private final Map<String, Long> rowsPerFile = new HashMap<>();
    private final Map<String, List<Path>> written = new ConcurrentHashMap<>();
    private RollingFiles files;

    private CsvTarget(Path dir) {
        this.dir = Objects.requireNonNull(dir, "dir");
    }

    /** CSV files under {@code dir}. */
    public static CsvTarget at(Path dir) {
        return new CsvTarget(dir);
    }

    /** The characters of the file. */
    public CsvTarget format(CsvFormat format) {
        this.format = Objects.requireNonNull(format, "format");
        return this;
    }

    /** Changes some characters of the format given so far. */
    public CsvTarget format(UnaryOperator<CsvFormat.Builder> change) {
        return format(change.apply(format.toBuilder()).build());
    }

    /** How each kind of value becomes text. */
    public CsvTarget values(CsvValues values) {
        this.values = Objects.requireNonNull(values, "values");
        return this;
    }

    /** Changes some rules of the values given so far. */
    public CsvTarget values(UnaryOperator<CsvValues.Builder> change) {
        return values(change.apply(values.toBuilder()).build());
    }

    /** A function of its own for the column of this name, in every source that has one. */
    public CsvTarget column(String name, ColumnFormatter formatter) {
        columnFormatters.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(formatter, "formatter"));
        return this;
    }

    /** The same number of rows in every file, instead of a file size per source. */
    public CsvTarget fileRows(long rows) {
        if (rows < 1) {
            throw new IllegalArgumentException("a file holds at least one row");
        }
        this.fileRows = rows;
        return this;
    }

    /** The size a file reaches on disk, for sources without {@link #fileRows(long)}; 256 MB by default. */
    public CsvTarget targetFileBytes(long bytes) {
        if (bytes < 1) {
            throw new IllegalArgumentException("a file has at least one byte");
        }
        this.targetFileBytes = bytes;
        return this;
    }

    /** Whether the files are compressed with gzip ({@code .csv.gz}). */
    public CsvTarget gzip(boolean gzip) {
        this.gzip = gzip;
        return this;
    }

    /** Hears of every complete file, on the thread of its part, while the other parts read on. */
    public CsvTarget onFile(RollingFiles.Complete onFile) {
        this.onFile = Objects.requireNonNull(onFile, "onFile");
        return this;
    }

    @Override
    public void prepare(ExtractProfile profile, List<ExtractPlanner.Estimate> estimates) {
        FileSizing sizing = new FileSizing(targetFileBytes, gzip ? GZIP_PER_ROW : TEXT_PER_ROW);
        for (ExtractPlanner.Estimate e : estimates) {
            rowsPerFile.put(e.name(), fileRows > 0 ? fileRows : sizing.rowsPerFile(e));
        }
        files = new RollingFiles(dir, gzip ? "csv.gz" : "csv", f -> {
            written.computeIfAbsent(f.source(), k -> new CopyOnWriteArrayList<>()).add(f.path());
            onFile.file(f);
        });
    }

    @Override
    public BatchSink open(String source, int part, Columns columns) {
        if (files == null) {
            throw new IllegalStateException("the target was not prepared");
        }
        ValueText[] texts = new ValueText[columns.size()];
        for (int c = 0; c < texts.length; c++) {
            texts[c] = text(columns.get(c));
        }
        long rows = rowsPerFile.getOrDefault(source, fileRows > 0 ? fileRows : 1_000_000);
        return files.sink(source, part, rows, path -> new FileWriter(path, columns, texts));
    }

    @Override
    public List<Path> files(String source) {
        return List.copyOf(written.getOrDefault(source, List.of()));
    }

    /** The text of the value at a row of a batch; never called for a null. */
    @FunctionalInterface
    private interface ValueText {
        String of(ColumnBatch batch, int column, int row);
    }

    private ValueText text(Column column) {
        ColumnFormatter own = columnFormatters.get(column.name());
        if (own != null) {
            return (b, c, r) -> own.format(column, b.getObject(c, r));
        }
        return switch (column.kind()) {
            case LONG -> (b, c, r) -> number(Long.toString(b.getLong(c, r)));
            case INT -> (b, c, r) -> number(Integer.toString(b.getInt(c, r)));
            case DOUBLE -> (b, c, r) -> number(Double.toString(b.getDouble(c, r)));
            case FLOAT -> (b, c, r) -> number(Float.toString(b.getFloat(c, r)));
            case BOOLEAN -> (b, c, r) -> b.getBoolean(c, r) ? values.trueText() : values.falseText();
            case DECIMAL -> (b, c, r) -> number(((BigDecimal) b.getObject(c, r)).toPlainString());
            case DATE -> {
                DateTimeFormatter f = pattern(values.datePattern(), DateTimeFormatter.ISO_LOCAL_DATE);
                yield (b, c, r) -> f.format((LocalDate) b.getObject(c, r));
            }
            case TIME -> {
                DateTimeFormatter f = pattern(values.timePattern(), DateTimeFormatter.ISO_LOCAL_TIME);
                yield (b, c, r) -> f.format((LocalTime) b.getObject(c, r));
            }
            case TIMESTAMP -> {
                DateTimeFormatter f = pattern(values.timestampPattern(), DateTimeFormatter.ISO_LOCAL_DATE_TIME);
                yield (b, c, r) -> f.format((LocalDateTime) b.getObject(c, r));
            }
            case TIMESTAMP_TZ -> {
                DateTimeFormatter f = pattern(values.timestampPattern(), DateTimeFormatter.ISO_OFFSET_DATE_TIME);
                yield (b, c, r) -> f.format(((OffsetDateTime) b.getObject(c, r)).atZoneSameInstant(values.zone()));
            }
            case BINARY -> values.binary() == CsvValues.Binary.HEX
                    ? (b, c, r) -> HexFormat.of().formatHex((byte[]) b.getObject(c, r))
                    : (b, c, r) -> Base64.getEncoder().encodeToString((byte[]) b.getObject(c, r));
            case TEXT -> (b, c, r) -> (String) b.getObject(c, r);
        };
    }

    private static DateTimeFormatter pattern(String pattern, DateTimeFormatter iso) {
        return pattern == null ? iso : DateTimeFormatter.ofPattern(pattern);
    }

    /** A number written with the decimal and group separators of the values. */
    private String number(String plain) {
        if (values.decimalSeparator() == '.' && values.groupSeparator() == null) {
            return plain;
        }
        int exponent = Math.max(plain.indexOf('E'), plain.indexOf('e'));
        String mantissa = exponent < 0 ? plain : plain.substring(0, exponent);
        String rest = exponent < 0 ? "" : plain.substring(exponent);
        boolean negative = mantissa.startsWith("-");
        String digits = negative ? mantissa.substring(1) : mantissa;
        int point = digits.indexOf('.');
        String whole = point < 0 ? digits : digits.substring(0, point);
        String fraction = point < 0 ? null : digits.substring(point + 1);
        StringBuilder sb = new StringBuilder(plain.length() + 8);
        if (negative) {
            sb.append('-');
        }
        if (values.groupSeparator() == null || exponent >= 0) {
            sb.append(whole);
        } else {
            for (int i = 0; i < whole.length(); i++) {
                if (i > 0 && (whole.length() - i) % 3 == 0) {
                    sb.append(values.groupSeparator());
                }
                sb.append(whole.charAt(i));
            }
        }
        if (fraction != null) {
            sb.append(values.decimalSeparator()).append(fraction);
        }
        return sb.append(rest).toString();
    }

    /** One file: a FastCSV writer over a buffered, optionally compressed stream. */
    private final class FileWriter implements RollingFiles.FileWriter {

        private final CsvWriter csv;
        private final ValueText[] texts;
        private final String[] record;

        FileWriter(Path path, Columns columns, ValueText[] texts) throws IOException {
            this.texts = texts;
            this.record = new String[texts.length];
            OutputStream out = Files.newOutputStream(path);
            OutputStream stream = gzip ? new GZIPOutputStream(out, 1 << 16) : out;
            Writer writer = new BufferedWriter(new OutputStreamWriter(stream, format.charset()), 1 << 16);
            if (format.byteOrderMark()) {
                writer.write('﻿');
            }
            CsvWriter.CsvWriterBuilder builder = CsvWriter.builder().fieldSeparator(format.fieldSeparator())
                    .quoteCharacter(format.quoteCharacter()).commentCharacter(format.commentCharacter())
                    .lineDelimiter(switch (format.lineDelimiter()) {
                        case LF -> LineDelimiter.LF;
                        case CRLF -> LineDelimiter.CRLF;
                        case CR -> LineDelimiter.CR;
                        case PLATFORM -> LineDelimiter.PLATFORM;
                    });
            switch (format.quoteStrategy()) {
                case ALWAYS -> builder.quoteStrategy(QuoteStrategies.ALWAYS);
                case NON_EMPTY -> builder.quoteStrategy(QuoteStrategies.NON_EMPTY);
                case EMPTY -> builder.quoteStrategy(QuoteStrategies.EMPTY);
                case REQUIRED -> {
                }
            }
            this.csv = builder.build(writer);
            if (format.header()) {
                String[] names = new String[columns.size()];
                for (int c = 0; c < names.length; c++) {
                    names[c] = columns.get(c).name();
                }
                csv.writeRecord(names);
            }
        }

        @Override
        public void write(ColumnBatch rows) {
            for (int r = 0; r < rows.rows(); r++) {
                for (int c = 0; c < texts.length; c++) {
                    record[c] = rows.isNull(c, r) ? format.nullText() : texts[c].of(rows, c, r);
                }
                csv.writeRecord(record);
            }
        }

        @Override
        public void finish() throws IOException {
            csv.close();
        }

        @Override
        public void abort(Throwable cause) {
            try {
                csv.close();
            } catch (IOException | RuntimeException e) {
                cause.addSuppressed(e);
            }
        }
    }
}

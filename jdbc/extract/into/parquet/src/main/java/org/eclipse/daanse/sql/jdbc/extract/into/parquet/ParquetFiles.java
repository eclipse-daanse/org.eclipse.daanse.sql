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
package org.eclipse.daanse.sql.jdbc.extract.into.parquet;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.regex.Pattern;

import org.apache.arrow.c.ArrowArrayStream;
import org.apache.arrow.c.Data;
import org.apache.arrow.memory.BufferAllocator;
import org.apache.arrow.memory.RootAllocator;
import org.apache.arrow.vector.ipc.ArrowReader;
import org.apache.arrow.vector.types.pojo.Schema;
import org.duckdb.DuckDBConnection;
import org.eclipse.daanse.sql.jdbc.extract.common.ColumnBatch;
import org.eclipse.daanse.sql.jdbc.extract.common.Columns;
import org.eclipse.daanse.sql.jdbc.extract.common.Sinks;
import org.eclipse.daanse.sql.jdbc.extract.into.arrow.ArrowColumns;
import org.eclipse.daanse.sql.jdbc.extract.into.common.RollingFiles;

/**
 * Writes the rows of a parallel read into Parquet files: every part of every source writes its own files, and a file
 * is completed and handed on as soon as it holds {@link Settings#rowsPerFile()} rows, while the part reads on
 * ({@link RollingFiles}). The rows go as Arrow batches into an embedded DuckDB, which writes the files. A part that
 * fails ends its COPY, gives back its Arrow memory and deletes its unfinished file.
 */
public final class ParquetFiles implements AutoCloseable {

    /** The codecs DuckDB writes Parquet with. */
    public static final Set<String> CODECS = Set.of("zstd", "snappy", "gzip", "lz4", "lz4_raw", "brotli",
            "uncompressed");

    /**
     * How the files of one source are written.
     *
     * @param compression  the codec, one of {@link #CODECS}
     * @param rowGroupRows the rows of one row group
     * @param rowsPerFile  the rows of one file before it is completed and handed on
     */
    public record Settings(String compression, int rowGroupRows, long rowsPerFile) {

        /** Checks the components. */
        public Settings {
            if (compression == null || !CODECS.contains(compression)) {
                throw new IllegalArgumentException("unknown Parquet codec " + compression + "; known: " + CODECS);
            }
            if (rowGroupRows < 1 || rowsPerFile < 1) {
                throw new IllegalArgumentException("row group and file size must be at least 1");
            }
        }

        /** zstd, row groups of 122 880 rows, a million rows a file. */
        public static Settings defaults() {
            return new Settings("zstd", 122_880, 1_000_000);
        }
    }

    /**
     * The embedded DuckDB that writes the files.
     *
     * @param threads       the threads it writes with
     * @param memoryLimit   the most memory it may take, as DuckDB writes it ({@code 4GB}, {@code 512MiB}), or
     *                      {@code null} for DuckDB's own limit (most of the machine's memory)
     * @param tempDirectory where it spills when the memory is not enough, or {@code null} for DuckDB's choice
     */
    public record Engine(int threads, String memoryLimit, Path tempDirectory) {

        private static final Pattern MEMORY = Pattern
                .compile("\\d+(\\.\\d+)?\\s*(B|KB|MB|GB|TB|KiB|MiB|GiB|TiB)");

        /** Checks the components. */
        public Engine {
            if (threads < 1) {
                throw new IllegalArgumentException("at least one thread");
            }
            if (memoryLimit != null && !MEMORY.matcher(memoryLimit.trim()).matches()) {
                throw new IllegalArgumentException("a memory limit like 4GB or 512MiB, not " + memoryLimit);
            }
        }

        /** Half the client's cores, DuckDB's own memory limit and spill folder. */
        public static Engine defaults() {
            return new Engine(Math.max(1, Runtime.getRuntime().availableProcessors() / 2), null, null);
        }
    }

    private static final ColumnBatch END = ColumnBatch.of(new Columns(List.of()), List.of());
    private static final ColumnBatch ABORT = ColumnBatch.of(new Columns(List.of()), List.of());
    /** How long an abort waits for the COPY of the file to end. */
    private static final long ABORT_WAIT_SECONDS = 60;

    private final RollingFiles files;
    private final Connection duck;
    private final BufferAllocator root = new RootAllocator();
    private final ExecutorService writers = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "parquet-write");
        t.setDaemon(true);
        return t;
    });
    private final AtomicLong streams = new AtomicLong();

    /**
     * @param dir      the folder; each source gets a folder of its own below it
     * @param engine   the embedded DuckDB that writes the files
     * @param complete hears of every complete file
     */
    public ParquetFiles(Path dir, Engine engine, RollingFiles.Complete complete) throws SQLException {
        this.files = new RollingFiles(dir, "parquet", complete);
        this.duck = DriverManager.getConnection("jdbc:duckdb:");
        try (Statement s = duck.createStatement()) {
            s.execute("SET threads = " + engine.threads());
            if (engine.memoryLimit() != null) {
                s.execute("SET memory_limit = '" + engine.memoryLimit().trim() + "'");
            }
            if (engine.tempDirectory() != null) {
                s.execute("SET temp_directory = '"
                        + engine.tempDirectory().toAbsolutePath().toString().replace("'", "''") + "'");
            }
        } catch (SQLException | RuntimeException e) {
            duck.close();
            throw e;
        }
    }

    /** One writer per part, all with {@code settings}. */
    public Sinks sinks(Settings settings) {
        return sinks(source -> settings);
    }

    /** One writer per part, with the settings of its source, for example from a plan. */
    public Sinks sinks(Function<String, Settings> perSource) {
        return (source, part, kinds) -> {
            Settings settings = perSource.apply(source);
            ArrowColumns columns = ArrowColumns.of(kinds);
            return files.sink(source, part, settings.rowsPerFile(), path -> new FileWriter(path, columns, settings));
        };
    }

    @Override
    public void close() throws SQLException {
        writers.shutdownNow();
        try {
            duck.close();
        } finally {
            root.close();
        }
    }

    /** One file: the batches go through a queue into one COPY on a thread of its own. */
    private final class FileWriter implements RollingFiles.FileWriter {

        final Path path;
        private final BlockingQueue<ColumnBatch> queue = new ArrayBlockingQueue<>(4);
        private final BufferAllocator allocator;
        private final ArrowArrayStream stream;
        private final Future<?> copy;

        FileWriter(Path path, ArrowColumns columns, Settings settings) throws SQLException {
            this.path = path;
            this.allocator = root.newChildAllocator(path.toString(), 0, Long.MAX_VALUE);
            ArrowReader reader = new ArrowReader(allocator) {
                @Override
                public boolean loadNextBatch() throws IOException {
                    ColumnBatch batch;
                    try {
                        batch = queue.take();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException(e);
                    }
                    if (batch == END) {
                        return false;
                    }
                    if (batch == ABORT) {
                        throw new IOException("the part failed");
                    }
                    columns.fill(getVectorSchemaRoot(), batch);
                    return true;
                }

                @Override
                public long bytesRead() {
                    return 0;
                }

                @Override
                protected void closeReadSource() {
                }

                @Override
                protected Schema readSchema() {
                    return columns.schema();
                }
            };
            this.stream = ArrowArrayStream.allocateNew(allocator);
            Data.exportArrayStream(allocator, reader, stream);
            String name = "src_" + streams.incrementAndGet();
            DuckDBConnection connection = (DuckDBConnection) duck.unwrap(DuckDBConnection.class).duplicate();
            connection.registerArrowStream(name, stream);
            String target = path.toAbsolutePath().toString().replace("'", "''");
            String sql = "COPY (SELECT * FROM " + name + ") TO '" + target + "' (FORMAT parquet, COMPRESSION "
                    + settings.compression() + ", ROW_GROUP_SIZE " + settings.rowGroupRows() + ")";
            this.copy = writers.submit(() -> {
                try (connection; Statement s = connection.createStatement()) {
                    s.execute(sql);
                }
                return null;
            });
        }

        @Override
        public void write(ColumnBatch batch) throws Exception {
            push(batch);
        }

        private void push(ColumnBatch batch) throws Exception {
            while (!queue.offer(batch, 1, TimeUnit.SECONDS)) {
                if (copy.isDone()) {
                    copy.get();
                    throw new IllegalStateException("the writer of " + path + " ended early");
                }
            }
        }

        @Override
        public void finish() throws Exception {
            push(END);
            copy.get();
            release();
        }

        /** Ends the COPY with a failure: the batches still queued are dropped, and the reader fails on the mark. */
        @Override
        public void abort(Throwable cause) {
            queue.clear();
            queue.offer(ABORT);
            try {
                copy.get(ABORT_WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                copy.cancel(true);
                Thread.currentThread().interrupt();
            } catch (TimeoutException e) {
                copy.cancel(true);
                cause.addSuppressed(e);
            } catch (ExecutionException e) {
                // the COPY fails on the mark; that is the way it ends
            }
            try {
                release();
            } catch (RuntimeException e) {
                cause.addSuppressed(e);
            }
        }

        private void release() {
            try {
                stream.close();
            } finally {
                allocator.close();
            }
        }
    }
}

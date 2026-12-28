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

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.eclipse.daanse.sql.jdbc.extract.common.BatchSink;
import org.eclipse.daanse.sql.jdbc.extract.common.Columns;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractPlanner;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractProfile;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractTarget;
import org.eclipse.daanse.sql.jdbc.extract.into.common.FileSizing;
import org.eclipse.daanse.sql.jdbc.extract.into.common.RollingFiles;

/**
 * Parquet files as the target of an extract: one folder per source, rolling files per part, each handed on as soon as
 * it is complete. Without settings of its own, a file of a source holds the rows of about 256 MB of Parquet
 * ({@link FileSizing}), a row group about 128 MB of rows (between 100 000 and 1 000 000), and DuckDB writes with
 * one thread per two connections of the client's cores.
 *
 * <pre>{@code
 * ParquetTarget.at(dir).codec("zstd").fileRows(5_000_000).onFile(file -> upload(file))
 * }</pre>
 */
public final class ParquetTarget implements ExtractTarget {

    private static final int MIN_ROW_GROUP = 100_000;
    private static final int MAX_ROW_GROUP = 1_000_000;
    private static final long ROW_GROUP_BYTES = 128L << 20;

    private final Path dir;
    private String codec = "zstd";
    private long fileRows;
    private int rowGroupRows;
    private int threads;
    private String memoryLimit;
    private Path tempDirectory;
    private FileSizing sizing = FileSizing.defaults();
    private RollingFiles.Complete onFile = f -> {
    };
    private final Map<String, ParquetFiles.Settings> settings = new HashMap<>();
    private final Map<String, List<Path>> written = new ConcurrentHashMap<>();
    private ParquetFiles files;

    private ParquetTarget(Path dir) {
        this.dir = dir;
    }

    /** Parquet files under {@code dir}. */
    public static ParquetTarget at(Path dir) {
        return new ParquetTarget(dir);
    }

    /** The codec, one of {@link ParquetFiles#CODECS}; {@code zstd} by default. */
    public ParquetTarget codec(String codec) {
        String c = codec.toLowerCase(Locale.ROOT);
        if (!ParquetFiles.CODECS.contains(c)) {
            throw new IllegalArgumentException("unknown Parquet codec " + codec + "; known: " + ParquetFiles.CODECS);
        }
        this.codec = c;
        return this;
    }

    /** The most memory the writing DuckDB may take ({@code 4GB}, {@code 512MiB}); its own limit by default. */
    public ParquetTarget memoryLimit(String limit) {
        this.memoryLimit = limit;
        return this;
    }

    /** Where the writing DuckDB spills when its memory is not enough; its own choice by default. */
    public ParquetTarget tempDirectory(Path folder) {
        this.tempDirectory = folder;
        return this;
    }

    /** The same number of rows in every file, instead of a file size per source. */
    public ParquetTarget fileRows(long rows) {
        if (rows < 1) {
            throw new IllegalArgumentException("a file holds at least one row");
        }
        this.fileRows = rows;
        return this;
    }

    /** The rows of a row group, instead of about 128 MB. */
    public ParquetTarget rowGroupRows(int rows) {
        if (rows < 1) {
            throw new IllegalArgumentException("a row group holds at least one row");
        }
        this.rowGroupRows = rows;
        return this;
    }

    /** How large a file grows, for sources without {@link #fileRows(long)}. */
    public ParquetTarget sizing(FileSizing sizing) {
        this.sizing = sizing;
        return this;
    }

    /** The threads DuckDB writes with, instead of one per two connections of the client's cores. */
    public ParquetTarget threads(int threads) {
        if (threads < 1) {
            throw new IllegalArgumentException("at least one thread");
        }
        this.threads = threads;
        return this;
    }

    /** Hears of every complete file, on the thread of its part, while the other parts read on. */
    public ParquetTarget onFile(RollingFiles.Complete onFile) {
        this.onFile = onFile;
        return this;
    }

    @Override
    public void prepare(ExtractProfile profile, List<ExtractPlanner.Estimate> estimates) throws Exception {
        // measured: many parts with one writer thread each beat few parts with more
        int writers = threads > 0 ? threads
                : Math.max(1, Runtime.getRuntime().availableProcessors() / (2 * profile.connections()));
        for (ExtractPlanner.Estimate e : estimates) {
            long rows = fileRows > 0 ? fileRows : sizing.rowsPerFile(e);
            int group = rowGroupRows > 0 ? rowGroupRows
                    : (int) Math.max(MIN_ROW_GROUP, Math.min(MAX_ROW_GROUP, (long) (ROW_GROUP_BYTES / e.rowBytes())));
            settings.put(e.name(), new ParquetFiles.Settings(codec, (int) Math.min(group, rows), rows));
        }
        files = new ParquetFiles(dir, new ParquetFiles.Engine(writers, memoryLimit, tempDirectory), f -> {
            written.computeIfAbsent(f.source(), k -> new CopyOnWriteArrayList<>()).add(f.path());
            onFile.file(f);
        });
    }

    @Override
    public BatchSink open(String source, int part, Columns columns) throws Exception {
        if (files == null) {
            throw new IllegalStateException("the target was not prepared");
        }
        return files.sinks(settings::get).open(source, part, columns);
    }

    @Override
    public List<Path> files(String source) {
        return List.copyOf(written.getOrDefault(source, List.of()));
    }

    @Override
    public void close() throws Exception {
        if (files != null) {
            files.close();
        }
    }
}

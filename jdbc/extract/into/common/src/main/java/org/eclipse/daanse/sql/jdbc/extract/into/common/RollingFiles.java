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
package org.eclipse.daanse.sql.jdbc.extract.into.common;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Objects;

import org.eclipse.daanse.sql.jdbc.extract.common.BatchSink;
import org.eclipse.daanse.sql.jdbc.extract.common.ColumnBatch;

/**
 * The files of a file target under one folder: every part of every source writes its own files, one after the other,
 * each up to a number of rows. A file is written under a temporary name ({@code .tmp} appended) and gets its own name
 * only when it is complete, so whoever watches the folder never sees half a file; then {@link Complete} hears of it,
 * while the part reads on. A part that fails deletes the file it was writing; files it completed before stay, they
 * were handed on already.
 *
 * <p>
 * The format is not known here: a target gives a {@link FileWriters} that writes one file of its format.
 */
public final class RollingFiles {

    /**
     * A complete file.
     *
     * @param source the name of the source its rows come from
     * @param part   the part of the source
     * @param index  the number of the file within its part, from 0
     */
    public record File(String source, int part, int index, Path path, long rows) {
    }

    /** Hears of each file once it is complete, on the thread of its part. */
    @FunctionalInterface
    public interface Complete {
        /** A file is complete under its own name. */
        void file(File file) throws Exception;
    }

    /** Writes the rows of one file of a format. */
    public interface FileWriter {

        /** The next rows of the file; the batch is not changed afterwards, and the writer may keep it. */
        void write(ColumnBatch rows) throws Exception;

        /** Ends the file; it is complete on disk when this returns. */
        void finish() throws Exception;

        /** Ends the file without completing it and gives back what the writer holds. Does not throw. */
        void abort(Throwable cause);
    }

    /** Opens the writer of one file at a path, which does not exist yet. */
    @FunctionalInterface
    public interface FileWriters {
        /** Opens the writer of a file at {@code path}, which does not exist yet. */
        FileWriter open(Path path) throws Exception;
    }

    private static final String TEMPORARY = ".tmp";

    private final Path dir;
    private final String extension;
    private final Complete complete;

    /**
     * @param dir       the folder; each source gets a folder of its own below it
     * @param extension the extension of the files, without the dot, for example {@code parquet}
     * @param complete  hears of every complete file
     */
    public RollingFiles(Path dir, String extension, Complete complete) {
        this.dir = Objects.requireNonNull(dir, "dir");
        this.extension = Objects.requireNonNull(extension, "extension");
        this.complete = Objects.requireNonNull(complete, "complete");
    }

    /**
     * The sink of one part: its rows go into files of at most {@code rowsPerFile} rows, named
     * {@code part-<part>-<index>.<extension>} in the folder of the source.
     */
    public BatchSink sink(String source, int part, long rowsPerFile, FileWriters writers) {
        if (rowsPerFile < 1) {
            throw new IllegalArgumentException("a file holds at least one row");
        }
        return new PartFiles(source, part, rowsPerFile, writers);
    }

    /** The folder of the files of {@code source}: its name, every character a file name may not hold replaced. */
    public Path folder(String source) {
        return dir.resolve(source.replaceAll("[^A-Za-z0-9._-]", "_"));
    }

    /** The files of one part, written one after the other. */
    private final class PartFiles implements BatchSink {

        private final String source;
        private final int part;
        private final long rowsPerFile;
        private final FileWriters writers;
        private FileWriter current;
        private Path written;
        private long rows;
        private int index;

        PartFiles(String source, int part, long rowsPerFile, FileWriters writers) {
            this.source = source;
            this.part = part;
            this.rowsPerFile = rowsPerFile;
            this.writers = writers;
        }

        @Override
        public void accept(ColumnBatch batch) throws Exception {
            int at = 0;
            while (at < batch.rows()) {
                if (current == null) {
                    open();
                }
                int take = (int) Math.min(batch.rows() - at, rowsPerFile - rows);
                current.write(at == 0 && take == batch.rows() ? batch : batch.slice(at, at + take));
                rows += take;
                at += take;
                if (rows >= rowsPerFile) {
                    finish();
                }
            }
        }

        @Override
        public void end() throws Exception {
            if (current != null) {
                finish();
            }
        }

        @Override
        public void abort(Throwable cause) {
            if (current != null) {
                FileWriter failed = current;
                current = null;
                failed.abort(cause);
                delete(written, cause);
            }
        }

        private void open() throws Exception {
            Path folder = folder(source);
            Files.createDirectories(folder);
            written = folder.resolve(name() + TEMPORARY);
            Files.deleteIfExists(written);
            rows = 0;
            current = writers.open(written);
        }

        private void finish() throws Exception {
            FileWriter done = current;
            current = null;
            Path temporary = written;
            try {
                done.finish();
            } catch (Exception | Error e) {
                done.abort(e);
                delete(temporary, e);
                throw e;
            }
            Path target = temporary.resolveSibling(name());
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            File file = new File(source, part, index++, target, rows);
            complete.file(file);
        }

        private String name() {
            return String.format(Locale.ROOT, "part-%04d-%05d.%s", part, index, extension);
        }
    }

    private static void delete(Path file, Throwable cause) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            cause.addSuppressed(e);
        }
    }
}

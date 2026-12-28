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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.eclipse.daanse.sql.jdbc.extract.common.BatchSink;
import org.eclipse.daanse.sql.jdbc.extract.common.Column;
import org.eclipse.daanse.sql.jdbc.extract.common.ColumnBatch;
import org.eclipse.daanse.sql.jdbc.extract.common.ColumnKind;
import org.eclipse.daanse.sql.jdbc.extract.common.Columns;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Files roll by rows, appear under their own name only when complete, and a failed part leaves no half file. */
class RollingFilesTest {

    @TempDir
    Path dir;

    /** Writes one line per row; while it writes, the file exists only under its temporary name. */
    private class Lines implements RollingFiles.FileWriter {

        final Path path;
        final List<String> lines = new ArrayList<>();
        boolean aborted;

        Lines(Path path) {
            this.path = path;
        }

        @Override
        public void write(ColumnBatch rows) throws IOException {
            assertThat(path.getFileName().toString()).endsWith(".tmp");
            for (int r = 0; r < rows.rows(); r++) {
                lines.add(String.valueOf(rows.getLong(0, r)));
            }
            Files.write(path, lines);
        }

        @Override
        public void finish() throws IOException {
        }

        @Override
        public void abort(Throwable cause) {
            aborted = true;
        }
    }

    private static final Columns ID = new Columns(List.of(Column.of("id", ColumnKind.LONG)));

    private static ColumnBatch rows(int from, int to) {
        List<Object[]> rows = new ArrayList<>();
        for (long i = from; i < to; i++) {
            rows.add(new Object[] { i });
        }
        return ColumnBatch.of(ID, rows);
    }

    private List<Path> files() throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile).sorted().toList();
        }
    }

    @Test
    void filesRollByRowsAndAreHandedOnUnderTheirOwnName() throws Exception {
        List<RollingFiles.File> complete = new ArrayList<>();
        RollingFiles files = new RollingFiles(dir, "txt", f -> {
            assertThat(f.path()).exists();
            complete.add(f);
        });
        BatchSink sink = files.sink("shop.Sales of day", 3, 4, Lines::new);

        sink.accept(rows(0, 6));
        assertThat(complete).hasSize(1);
        sink.accept(rows(6, 10));
        sink.end();

        assertThat(complete).extracting(RollingFiles.File::rows).containsExactly(4L, 4L, 2L);
        assertThat(complete).extracting(RollingFiles.File::index).containsExactly(0, 1, 2);
        assertThat(complete.get(0).path()).isEqualTo(dir.resolve("shop.Sales_of_day/part-0003-00000.txt"));
        assertThat(Files.readAllLines(complete.get(2).path())).containsExactly("8", "9");
        assertThat(files()).as("no temporary file left").allSatisfy(p -> assertThat(p.toString()).endsWith(".txt"));
    }

    @Test
    void aFailedPartDeletesTheFileItWasWritingAndKeepsTheCompleteOnes() throws Exception {
        List<RollingFiles.File> complete = new ArrayList<>();
        List<Lines> writers = new ArrayList<>();
        RollingFiles files = new RollingFiles(dir, "txt", complete::add);
        BatchSink sink = files.sink("sales", 0, 4, path -> {
            Lines l = new Lines(path);
            writers.add(l);
            return l;
        });

        sink.accept(rows(0, 6));
        assertThat(files()).hasSize(2);
        sink.abort(new IllegalStateException("the connection was lost"));

        assertThat(writers.get(1).aborted).isTrue();
        assertThat(files()).containsExactly(complete.get(0).path());
    }

    @Test
    void aFileThatCannotBeFinishedIsDeletedAndTheFailureThrown() throws Exception {
        RollingFiles files = new RollingFiles(dir, "txt", f -> {
        });
        List<Lines> writers = new ArrayList<>();
        BatchSink sink = files.sink("sales", 0, 100, path -> {
            Lines l = new Lines(path) {
                @Override
                public void finish() throws IOException {
                    throw new IOException("disk full");
                }
            };
            writers.add(l);
            return l;
        });
        sink.accept(rows(0, 3));

        assertThatThrownBy(sink::end).hasMessage("disk full");
        assertThat(writers.get(0).aborted).isTrue();
        assertThat(files()).isEmpty();
        sink.abort(new IOException("disk full"));
        assertThat(files()).isEmpty();
    }
}

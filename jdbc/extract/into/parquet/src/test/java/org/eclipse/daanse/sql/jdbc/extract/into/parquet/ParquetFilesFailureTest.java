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

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.db.duckdb.DuckDbDialect;
import org.eclipse.daanse.sql.jdbc.consistent.ConsistentRead;
import org.eclipse.daanse.sql.jdbc.consistent.TestDataSources;
import org.eclipse.daanse.sql.jdbc.extract.common.BatchSink;
import org.eclipse.daanse.sql.jdbc.extract.common.ColumnBatch;
import org.eclipse.daanse.sql.jdbc.extract.common.ParallelExtract;
import org.eclipse.daanse.sql.jdbc.extract.common.ParallelExtract.Report;
import org.eclipse.daanse.sql.jdbc.extract.common.Sinks;
import org.eclipse.daanse.sql.jdbc.extract.common.TableRead;
import org.eclipse.daanse.sql.jdbc.extract.into.common.RollingFiles;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A part whose sink fails in the middle of its second file: the complete first file stays, the second leaves nothing
 * behind, and no writer thread and no Arrow memory outlive the files.
 */
class ParquetFilesFailureTest {

    @TempDir
    Path dir;

    @Test
    void aFailedPartLeavesNoHalfFileNoThreadAndNoMemory() throws Exception {
        DataSource ds = TestDataSources.url("jdbc:duckdb:" + dir.resolve("source.duckdb"), null, null);
        Path out = dir.resolve("out");
        List<RollingFiles.File> complete = new CopyOnWriteArrayList<>();
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE sales AS SELECT range AS id, range % 7 AS store FROM range(0, 10000)");
            DuckDbDialect dialect = new DuckDbDialect(DialectInitData.fromConnection(c));
            List<Report> reports;
            ParquetFiles.Settings settings = new ParquetFiles.Settings("zstd", 1_000, 1_500);
            try (ParquetFiles parquet = new ParquetFiles(out, new ParquetFiles.Engine(1, "1GB", null), complete::add);
                    ConsistentRead read = ConsistentRead.open(ds, dialect.consistentReadGenerator(),
                            ConsistentRead.Options.parallel(1))) {
                Sinks files = parquet.sinks(settings);
                Sinks failing = (source, part, columns) -> {
                    BatchSink inner = files.open(source, part, columns);
                    return new BatchSink() {
                        int batches;

                        @Override
                        public void accept(ColumnBatch rows) throws Exception {
                            if (++batches == 3) {
                                throw new IllegalStateException("the third batch");
                            }
                            inner.accept(rows);
                        }

                        @Override
                        public void end() throws Exception {
                            inner.end();
                        }

                        @Override
                        public void abort(Throwable cause) {
                            inner.abort(cause);
                        }
                    };
                };
                reports = ParallelExtract.run(read, dialect, List.of(TableRead.of(new TableReference("sales"))),
                        ParallelExtract.Options.parts(1).withFetchSize(1_000).withBatchSize(1_000), failing);
            }

            assertThat(reports.get(0).succeeded()).isFalse();
            assertThat(reports.get(0).failure()).hasMessage("the third batch");
            assertThat(complete).as("the first file was complete before the failure").hasSize(1);
            try (Stream<Path> walk = Files.walk(out)) {
                assertThat(walk.filter(Files::isRegularFile).toList()).containsExactly(complete.get(0).path());
            }
            try (Connection duck = DriverManager.getConnection("jdbc:duckdb:");
                    Statement q = duck.createStatement();
                    ResultSet rs = q.executeQuery("SELECT count(*) FROM read_parquet('"
                            + complete.get(0).path().toString().replace("'", "''") + "')")) {
                rs.next();
                assertThat(rs.getLong(1)).isEqualTo(1_500);
            }
        }
        assertThat(writerThreads()).as("writer threads after close").isZero();
    }

    /** The writer threads still alive, after they had a moment to end. */
    private static long writerThreads() throws InterruptedException {
        long alive = 0;
        for (int i = 0; i < 50; i++) {
            alive = Thread.getAllStackTraces().keySet().stream()
                    .filter(t -> t.getName().startsWith("parquet-write") || t.getName().startsWith("consistent-read"))
                    .count();
            if (alive == 0) {
                break;
            }
            Thread.sleep(100);
        }
        return alive;
    }
}

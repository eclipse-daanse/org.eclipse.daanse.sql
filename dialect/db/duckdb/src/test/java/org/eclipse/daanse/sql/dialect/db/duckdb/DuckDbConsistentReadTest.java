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
package org.eclipse.daanse.sql.dialect.db.duckdb;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;

import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.Test;

/** DuckDB holds a moment on one connection, has no storage ranges and estimates rows from its catalog. */
class DuckDbConsistentReadTest {

    private final DuckDbDialect dialect = new DuckDbDialect();

    @Test
    void noStorageRanges() {
        assertThat(dialect.readSplitGenerator().rangesQueries(new TableReference("sales"), 8, 0)).isEmpty();
    }

    @Test
    void theEstimateNamesTableAndSchemaAsLiterals() {
        assertThat(dialect.tableStatisticsGenerator().estimateQuery(
                new TableReference(Optional.of(new SchemaReference("main")), "it's"))).hasValue(
                        "SELECT estimated_size, -1 FROM duckdb_tables() WHERE table_name = 'it''s' AND schema_name = 'main' LIMIT 1");
    }
}

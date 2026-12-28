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
package org.eclipse.daanse.sql.dialect.db.postgresql;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;

import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.Test;

/** The statements of a consistent, split read on PostgreSQL; the database run is in the extract module. */
class PostgreSqlConsistentReadTest {

    private final PostgreSqlDialect dialect = new PostgreSqlDialect();

    @Test
    void pageBoundsComeOnlyFromTablesWithPagesOfTheirOwn() {
        TableReference table = new TableReference(Optional.of(new SchemaReference("shop")), "Sales");
        List<String> ways = dialect.readSplitGenerator().rangesQueries(table, 8);

        assertThat(ways).hasSize(1);
        assertThat(ways.get(0)).contains("to_regclass('\"shop\".\"Sales\"')", "c.relkind IN ('r', 'm')",
                "/ 8))", "generate_series(t.step, t.pages - 1, t.step)");
    }

    @Test
    void aRangeIsHalfOpenAndItsEndsMayStayOpen() {
        var split = dialect.readSplitGenerator();

        assertThat(split.range("t", "(8,0)", "(16,0)")).hasValue("t.ctid >= '(8,0)'::tid AND t.ctid < '(16,0)'::tid");
        assertThat(split.range("t", null, "(8,0)")).hasValue("t.ctid < '(8,0)'::tid");
        assertThat(split.range("t", "(16,0)", null)).hasValue("t.ctid >= '(16,0)'::tid");
        assertThat(split.range("t", null, null)).hasValue("TRUE");
    }

    @Test
    void theEstimateComesFromTheCatalog() {
        assertThat(dialect.tableStatisticsGenerator().estimateQuery(new TableReference("sales"))).hasValue(
                "SELECT c.reltuples::bigint, pg_relation_size(c.oid) FROM pg_class c WHERE c.oid = to_regclass('\"sales\"')");
    }

    @Test
    void furtherConnectionsImportTheExportedSnapshot() {
        var moment = dialect.consistentReadGenerator();

        assertThat(moment.momentQuery()).hasValue("SELECT pg_export_snapshot()");
        assertThat(moment.join("00000003-1")).containsExactly(
                "SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY", "SET TRANSACTION SNAPSHOT '00000003-1'");
    }
}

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

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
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
        List<String> ways = dialect.readSplitGenerator().rangesQueries(table, 8, 0);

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

    /** A statement of a driver with a prepare threshold, as the PostgreSQL driver's. */
    public interface ThresholdStatement extends Statement {
        void setPrepareThreshold(int threshold);
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
    }

    /** A statement whose connection describes every query with columns of {@code types}. */
    private static Statement statement(Class<? extends Statement> type, List<Object> calls,
            String... types) {
        ResultSetMetaData md = proxy(ResultSetMetaData.class, (p, m, a) -> switch (m.getName()) {
        case "getColumnCount" -> types.length;
        case "getColumnTypeName" -> types[(Integer) a[0] - 1];
        default -> null;
        });
        PreparedStatement described = proxy(PreparedStatement.class,
                (p, m, a) -> m.getName().equals("getMetaData") ? md : null);
        Connection connection = proxy(Connection.class,
                (p, m, a) -> m.getName().equals("prepareStatement") ? described : null);
        return proxy(type, (p, m, a) -> switch (m.getName()) {
        case "setPrepareThreshold" -> {
            calls.add(a[0]);
            yield null;
        }
        case "getConnection" -> connection;
        case "isWrapperFor" -> false;
        case "unwrap" -> p;
        default -> null;
        });
    }

    /**
     * A read asks the driver for binary results where every column keeps its value in them; a time with its zone or
     * an array keeps the text format, and a driver without the setting is left as it is.
     */
    @Test
    void aReadAsksForBinaryResultsWhereEveryColumnKeepsItsValue() throws Exception {
        var split = new PostgreSqlDialect().readSplitGenerator();
        List<Object> calls = new ArrayList<>();

        split.prepareRead(statement(ThresholdStatement.class, calls, "int8", "numeric", "date", "text"), "SELECT 1");
        assertThat(calls).as("safe columns").containsExactly(-1);

        split.prepareRead(statement(ThresholdStatement.class, calls, "int8", "timetz"), "SELECT 1");
        split.prepareRead(statement(ThresholdStatement.class, calls, "_int4"), "SELECT 1");
        split.prepareRead(statement(Statement.class, calls, "int8"), "SELECT 1");
        assertThat(calls).as("a time with its zone, an array, another driver").containsExactly(-1);
    }
}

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
package org.eclipse.daanse.sql.dialect.db.oracle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.eclipse.daanse.sql.dialect.api.generator.ConsistentReadGenerator.Sharing;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.Test;

/** The statements of a consistent, split read on Oracle; the database run is in the extract module. */
class OracleConsistentReadTest {

    private final OracleDialect dialect = new OracleDialect();

    /** Measured: a row sample cuts even ranges, a block sample takes its blocks in clusters. */
    @Test
    void rangesComeFromASampleOfRows() {
        List<String> ways = dialect.readSplitGenerator().rangesQueries(new TableReference("SALES"), 8, 0);

        assertThat(ways).singleElement().asString().contains("FROM \"SALES\" SAMPLE (1)", "NTILE(8)")
                .doesNotContain("BLOCK");
    }

    /**
     * The sample is as large as the parts need, about a thousand rows a part, as sorting it is the dear step; a table
     * of unknown size keeps one percent, and the share stays between a thousandth of a percent and ten percent.
     */
    @Test
    void theSampleIsAsLargeAsThePartsNeed() {
        var split = dialect.readSplitGenerator();

        assertThat(split.rangesQueries(new TableReference("SALES"), 128, 80_000_000).get(0)).contains("SAMPLE (0.16)");
        assertThat(OracleDialect.samplePercent(8, 0)).isEqualTo("1");
        assertThat(OracleDialect.samplePercent(8, 10_000)).isEqualTo("10");
        assertThat(OracleDialect.samplePercent(1, 1_000_000_000_000L)).isEqualTo("0.001");
        assertThat(OracleDialect.samplePercent(32, 3_000_000)).isEqualTo("1.067");
    }

    @Test
    void aTableOfAnotherSchemaIsLookedUpUnderItsOwner() {
        TableReference table = new TableReference(Optional.of(new SchemaReference("SHOP")), "Sales");

        assertThat(dialect.readSplitGenerator().rangesQueries(table, 4, 0).get(0))
                .contains("FROM \"SHOP\".\"Sales\" SAMPLE");
        assertThat(dialect.tableStatisticsGenerator().estimateQuery(table)).hasValueSatisfying(q -> assertThat(q)
                .contains("FROM ALL_TABLES WHERE owner = 'SHOP' AND table_name = 'Sales'", "num_rows * avg_row_len",
                        "'SHOP' = SYS_CONTEXT('USERENV', 'SESSION_USER')"));
        assertThat(dialect.tableStatisticsGenerator().estimateQuery(new TableReference("SALES"))).hasValueSatisfying(
                q -> assertThat(q).contains("owner = SYS_CONTEXT('USERENV', 'CURRENT_SCHEMA')", "USER_SEGMENTS"));
    }

    @Test
    void aRangeIsHalfOpenAndItsEndsMayStayOpen() {
        var split = dialect.readSplitGenerator();

        assertThat(split.range("t", "AAA", "BBB")).hasValue(
                "t.ROWID >= CHARTOROWID('AAA') AND t.ROWID < CHARTOROWID('BBB')");
        assertThat(split.range("t", null, "BBB")).hasValue("t.ROWID < CHARTOROWID('BBB')");
        assertThat(split.range("t", "AAA", null)).hasValue("t.ROWID >= CHARTOROWID('AAA')");
        assertThat(split.range("t", null, null)).hasValue("1 = 1");
    }

    @Test
    void everyStatementNamesTheMomentAndNoConnectionJoins() {
        var moment = dialect.consistentReadGenerator();

        assertThat(moment.sharing()).isEqualTo(Sharing.STATEMENTS);
        assertThat(moment.begin()).containsExactly("SET TRANSACTION READ ONLY");
        assertThat(moment.momentQuery()).hasValue("SELECT TIMESTAMP_TO_SCN(SYSTIMESTAMP) FROM DUAL");
        assertThat(moment.tableAt("\"SHOP\".\"SALES\"", " 4711 ")).isEqualTo("\"SHOP\".\"SALES\" AS OF SCN 4711");
        assertThat(moment.join("4711")).isEmpty();
        assertThat(moment.end()).isEmpty();
        assertThatThrownBy(() -> moment.tableAt("\"SALES\"", "1; DROP TABLE x")).as("only a number is a moment")
                .isInstanceOf(NumberFormatException.class);
    }

    /** A reading user gets no grant from SYS or a DBA: nothing the dialect sends may need one. */
    @Test
    void noStatementNeedsAGrantOfSysOrADba() {
        TableReference table = new TableReference(Optional.of(new SchemaReference("SHOP")), "SALES");
        var moment = dialect.consistentReadGenerator();
        List<String> sent = new ArrayList<>(moment.begin());
        sent.add(moment.momentQuery().orElseThrow());
        sent.add(moment.tableAt("\"SALES\"", "1"));
        sent.addAll(dialect.readSplitGenerator().rangesQueries(table, 4, 0));
        sent.add(dialect.tableStatisticsGenerator().estimateQuery(table).orElseThrow());

        assertThat(sent).allSatisfy(sql -> assertThat(sql.toUpperCase(Locale.ROOT)).as(sql)
                .doesNotContain("DBMS_FLASHBACK", "DBA_", "V$", "GV$", "CDB_", "SYS."));
    }
}

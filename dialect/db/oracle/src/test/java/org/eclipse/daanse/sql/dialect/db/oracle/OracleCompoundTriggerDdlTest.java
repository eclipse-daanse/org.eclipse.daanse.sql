/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.daanse.sql.dialect.db.oracle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Optional;

import org.eclipse.daanse.sql.dialect.api.generator.DdlGenerator;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.eclipse.daanse.sql.model.schema.Trigger.TriggerEvent;
import org.eclipse.daanse.sql.model.schema.Trigger.TriggerScope;
import org.eclipse.daanse.sql.model.schema.Trigger.TriggerTiming;
import org.junit.jupiter.api.Test;

/**
 * A compound trigger is written {@code FOR} its events {@code ON} its table, its body after it as Oracle keeps it:
 * no timing keyword and no {@code FOR EACH}, which its timing points name.
 */
class OracleCompoundTriggerDdlTest {

    private static final TableReference STOCK = new TableReference(
            Optional.of(new SchemaReference(Optional.empty(), "RT")), "STOCK", TableReference.TYPE_TABLE);

    private static final String BODY = """
            COMPOUND TRIGGER
                BEFORE STATEMENT IS BEGIN NULL; END BEFORE STATEMENT;
                AFTER EACH ROW IS BEGIN NULL; END AFTER EACH ROW;
            END TRG_STOCK;""";

    private final DdlGenerator ddl = new OracleDialect().ddlGenerator();

    @Test
    void theEventsJoinedByOrAndTheBodyAsKept() {
        assertThat(ddl.createCompoundTrigger("TRG_STOCK", List.of(TriggerEvent.INSERT, TriggerEvent.UPDATE), STOCK,
                null, BODY, false)).isEqualTo("CREATE TRIGGER \"TRG_STOCK\" FOR INSERT OR UPDATE ON \"RT\".\"STOCK\" "
                        + BODY);
    }

    @Test
    void orReplaceAndACondition() {
        assertThat(ddl.createCompoundTrigger("TRG_STOCK", List.of(TriggerEvent.UPDATE), STOCK, "NEW.QTY > 0", BODY,
                true)).isEqualTo("CREATE OR REPLACE TRIGGER \"TRG_STOCK\" FOR UPDATE ON \"RT\".\"STOCK\""
                        + " WHEN (NEW.QTY > 0) " + BODY);
    }

    @Test
    void anEventNamedTwiceIsWrittenOnce() {
        assertThat(ddl.createCompoundTrigger("TRG_STOCK",
                List.of(TriggerEvent.DELETE, TriggerEvent.INSERT, TriggerEvent.DELETE), STOCK, null, BODY, false))
                .startsWith("CREATE TRIGGER \"TRG_STOCK\" FOR DELETE OR INSERT ON ");
    }

    @Test
    void asATriggerOfOneEventTheScopeIsLeftOut() {
        assertThat(ddl.createTrigger("TRG_STOCK", TriggerTiming.COMPOUND, TriggerEvent.DELETE, STOCK,
                TriggerScope.ROW, null, BODY)).isEqualTo(
                        "CREATE TRIGGER \"TRG_STOCK\" FOR DELETE ON \"RT\".\"STOCK\" " + BODY);
    }

    @Test
    void notCallingAProcedure() {
        assertThatThrownBy(() -> ddl.createTriggerUsingProcedure("TRG_STOCK", "RT", TriggerTiming.COMPOUND,
                TriggerEvent.INSERT, STOCK, TriggerScope.STATEMENT, null, "TRG_STOCK_fn"))
                .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("TRG_STOCK");
    }

    @Test
    void noEventIsRefused() {
        assertThatThrownBy(() -> ddl.createCompoundTrigger("TRG_STOCK", List.of(), STOCK, null, BODY, false))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

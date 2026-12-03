/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.daanse.sql.dialect.db.postgresql;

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

/** PostgreSQL has no compound trigger: it refuses one, inline or calling its trigger function. */
class PostgreSqlCompoundTriggerTest {

    private static final TableReference STOCK = new TableReference(
            Optional.of(new SchemaReference(Optional.empty(), "rt")), "stock", TableReference.TYPE_TABLE);

    private static final String BODY = """
            COMPOUND TRIGGER
                AFTER EACH ROW IS BEGIN NULL; END AFTER EACH ROW;
            END trg_stock;""";

    private final DdlGenerator ddl = new PostgreSqlDialect().ddlGenerator();

    @Test
    void notInline() {
        assertThatThrownBy(() -> ddl.createTrigger("trg_stock", TriggerTiming.COMPOUND, TriggerEvent.INSERT, STOCK,
                TriggerScope.ROW, null, BODY)).isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("trg_stock");
        assertThatThrownBy(() -> ddl.createCompoundTrigger("trg_stock", List.of(TriggerEvent.INSERT), STOCK, null,
                BODY, false)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void notCallingItsFunction() {
        assertThatThrownBy(() -> ddl.createTriggerUsingProcedure("trg_stock", "rt", TriggerTiming.COMPOUND,
                TriggerEvent.INSERT, STOCK, TriggerScope.ROW, null, "trg_stock_fn"))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}

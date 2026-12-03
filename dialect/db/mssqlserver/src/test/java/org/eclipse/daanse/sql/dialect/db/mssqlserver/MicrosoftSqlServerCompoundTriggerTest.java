/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.daanse.sql.dialect.db.mssqlserver;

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
 * SQL Server has no compound trigger. It writes every trigger that is not {@code INSTEAD OF} as an {@code AFTER}
 * trigger; a compound one it refuses, in each way a trigger is asked of it.
 */
class MicrosoftSqlServerCompoundTriggerTest {

    private static final TableReference STOCK = new TableReference(
            Optional.of(new SchemaReference(Optional.empty(), "dbo")), "STOCK", TableReference.TYPE_TABLE);

    private static final String BODY = """
            COMPOUND TRIGGER
                AFTER EACH ROW IS BEGIN NULL; END AFTER EACH ROW;
            END TRG_STOCK;""";

    private final DdlGenerator ddl = new MicrosoftSqlServerDialect().ddlGenerator();

    @Test
    void notAsATriggerOfOneEvent() {
        assertThatThrownBy(() -> ddl.createTrigger("TRG_STOCK", TriggerTiming.COMPOUND, TriggerEvent.INSERT, STOCK,
                TriggerScope.STATEMENT, null, BODY)).isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("compound").hasMessageContaining("TRG_STOCK");
        assertThatThrownBy(() -> ddl.createTrigger("TRG_STOCK", TriggerTiming.COMPOUND, TriggerEvent.INSERT, STOCK,
                TriggerScope.STATEMENT, null, BODY, true)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void notWithItsEvents() {
        assertThatThrownBy(() -> ddl.createCompoundTrigger("TRG_STOCK", List.of(TriggerEvent.INSERT,
                TriggerEvent.UPDATE), STOCK, null, BODY, false)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void notCallingAProcedure() {
        assertThatThrownBy(() -> ddl.createTriggerUsingProcedure("TRG_STOCK", "dbo", TriggerTiming.COMPOUND,
                TriggerEvent.INSERT, STOCK, TriggerScope.STATEMENT, null, "TRG_STOCK_fn"))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}

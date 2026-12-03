/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.daanse.sql.dialect.db.oracle.container;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;

import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.api.generator.DdlGenerator;
import org.eclipse.daanse.sql.dialect.db.oracle.OracleDialect;
import org.eclipse.daanse.sql.jdbc.api.MetadataScope;
import org.eclipse.daanse.sql.dialect.db.oracle.metadata.OracleMetadataProvider;
import org.eclipse.daanse.sql.model.schema.Trigger;
import org.eclipse.daanse.sql.model.schema.Trigger.TriggerEvent;
import org.eclipse.daanse.sql.model.schema.Trigger.TriggerTiming;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.testcontainers.containers.JdbcDatabaseContainer;

/**
 * A compound trigger is read as one, with all its events and its body as Oracle keeps it, beside a trigger of one
 * timing on the same table. Written again from what was read, after the trigger is dropped, it compiles, fires, and
 * reads back the same; a {@code WHEN} condition goes with it.
 */
@EnabledIfSystemProperty(named = "integration.docker", matches = "true")
class OracleCompoundTriggerTest {

    private static final String IMAGE = "gvenzl/oracle-free:23.26.4-slim-faststart";

    @Test
    void readWrittenAgainAndReadTheSame() throws Exception {
        try (JdbcDatabaseContainer<?> ora = OracleContainers.of(IMAGE)) {
            ora.start();
            try (Connection c = DriverManager.getConnection(ora.getJdbcUrl(), ora.getUsername(), ora.getPassword());
                    Statement st = c.createStatement()) {
                String schema = ora.getUsername().toUpperCase();
                st.execute("CREATE TABLE STOCK (ID NUMBER, QTY NUMBER)");
                st.execute("CREATE TABLE STOCK_LOG (ROWS_SEEN NUMBER)");
                st.execute("CREATE TRIGGER TRG_STOCK_CHECK BEFORE INSERT ON STOCK FOR EACH ROW\nBEGIN NULL; END;");
                st.execute("""
                        CREATE TRIGGER TRG_STOCK FOR INSERT OR UPDATE ON STOCK COMPOUND TRIGGER
                            seen PLS_INTEGER := 0;
                            BEFORE STATEMENT IS BEGIN seen := 0; END BEFORE STATEMENT;
                            AFTER EACH ROW IS BEGIN seen := seen + 1; END AFTER EACH ROW;
                            AFTER STATEMENT IS BEGIN INSERT INTO STOCK_LOG VALUES (seen); END AFTER STATEMENT;
                        END TRG_STOCK;""");
                st.execute("""
                        CREATE TRIGGER TRG_STOCK_QTY FOR UPDATE ON STOCK WHEN (NEW.QTY > 0) COMPOUND TRIGGER
                            AFTER EACH ROW IS BEGIN NULL; END AFTER EACH ROW;
                        END TRG_STOCK_QTY;""");
                OracleMetadataProvider provider = new OracleMetadataProvider(MetadataScope.USER);

                List<Trigger> read = provider.getTriggers(c, null, schema, "STOCK");
                assertThat(read).extracting(Trigger::name, Trigger::timing, Trigger::events, Trigger::orientation,
                        Trigger::whenCondition).containsExactly(
                                tuple("TRG_STOCK", TriggerTiming.COMPOUND,
                                        List.of(TriggerEvent.INSERT, TriggerEvent.UPDATE), Optional.empty(),
                                        Optional.empty()),
                                tuple("TRG_STOCK_CHECK", TriggerTiming.BEFORE, List.of(TriggerEvent.INSERT),
                                        Optional.of("ROW"), Optional.empty()),
                                tuple("TRG_STOCK_QTY", TriggerTiming.COMPOUND, List.of(TriggerEvent.UPDATE),
                                        Optional.empty(), Optional.of("NEW.QTY > 0")));
                assertThat(read.get(0).body()).hasValueSatisfying(b -> assertThat(b).startsWith("COMPOUND TRIGGER")
                        .contains("AFTER EACH ROW IS").endsWith("END TRG_STOCK;"));
                assertThat(provider.getAllTriggers(c, null, schema)).containsExactlyInAnyOrderElementsOf(read);

                DdlGenerator ddl = new OracleDialect(DialectInitData.fromConnection(c)).ddlGenerator();
                for (Trigger compound : List.of(read.get(0), read.get(2))) {
                    String create = ddl.createCompoundTrigger(compound.name(), compound.events(), compound.table(),
                            compound.whenCondition().orElse(null), compound.body().orElseThrow(), false);
                    for (String drop : ddl.dropTriggerOnTable(compound.name(), compound.table(), false)) {
                        st.execute(drop);
                    }
                    st.execute(create);
                }
                assertThat(statusOf(st, "TRG_STOCK")).isEqualTo("VALID");
                assertThat(statusOf(st, "TRG_STOCK_QTY")).isEqualTo("VALID");

                st.execute("INSERT INTO STOCK SELECT LEVEL, LEVEL FROM DUAL CONNECT BY LEVEL <= 3");
                try (ResultSet rs = st.executeQuery("SELECT ROWS_SEEN FROM STOCK_LOG")) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getInt(1)).as("its sections share their state").isEqualTo(3);
                }

                assertThat(provider.getTriggers(c, null, schema, "STOCK")).isEqualTo(read);
            }
        }
    }

    private static String statusOf(Statement st, String trigger) throws SQLException {
        try (ResultSet rs = st.executeQuery(
                "SELECT STATUS FROM USER_OBJECTS WHERE OBJECT_TYPE = 'TRIGGER' AND OBJECT_NAME = '" + trigger + "'")) {
            return rs.next() ? rs.getString(1) : null;
        }
    }
}

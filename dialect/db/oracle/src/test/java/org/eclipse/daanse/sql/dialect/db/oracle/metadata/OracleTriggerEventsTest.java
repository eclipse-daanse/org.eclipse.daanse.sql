/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.daanse.sql.dialect.db.oracle.metadata;

import static org.assertj.core.api.Assertions.assertThat;

import org.eclipse.daanse.sql.model.schema.Trigger.TriggerEvent;
import org.junit.jupiter.api.Test;

/** {@code TRIGGERING_EVENT} as Oracle writes it, the DDL and system events with a trailing blank. */
class OracleTriggerEventsTest {

    @Test
    void theDmlEventsInTheirOrder() {
        assertThat(OracleMetadataProvider.mapOracleTriggerEvents("INSERT OR UPDATE OR DELETE"))
                .containsExactly(TriggerEvent.INSERT, TriggerEvent.UPDATE, TriggerEvent.DELETE);
        assertThat(OracleMetadataProvider.mapOracleTriggerEvents("UPDATE")).containsExactly(TriggerEvent.UPDATE);
        assertThat(OracleMetadataProvider.mapOracleTriggerEvents(" delete or insert "))
                .containsExactly(TriggerEvent.DELETE, TriggerEvent.INSERT);
    }

    @Test
    void aDdlOrSystemEventIsNone() {
        for (String event : new String[] { "LOGOFF ", "LOGON ", "CREATE ", "DDL ", "STARTUP ",
                "CREATE OR ALTER OR DROP OR TRUNCATE OR RENAME " }) {
            assertThat(OracleMetadataProvider.mapOracleTriggerEvents(event)).as(event).isEmpty();
        }
    }

    @Test
    void noEventIsNone() {
        assertThat(OracleMetadataProvider.mapOracleTriggerEvents(null)).isEmpty();
        assertThat(OracleMetadataProvider.mapOracleTriggerEvents("")).isEmpty();
    }
}

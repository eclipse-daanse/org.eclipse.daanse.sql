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

import org.eclipse.daanse.sql.model.schema.Trigger.TriggerTiming;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The timing and orientation of each {@code TRIGGER_TYPE} of Oracle's dictionary on a table or a view. */
class OracleTriggerTypeTest {

    @ParameterizedTest(name = "{0} -> {1} {2}")
    @CsvSource(nullValues = "-", value = { "BEFORE EACH ROW, BEFORE, ROW", "AFTER EACH ROW, AFTER, ROW",
            "BEFORE STATEMENT, BEFORE, STATEMENT", "AFTER STATEMENT, AFTER, STATEMENT", "INSTEAD OF, INSTEAD_OF, -",
            "COMPOUND, COMPOUND, -" })
    void timingAndOrientation(String triggerType, TriggerTiming timing, String orientation) {
        assertThat(OracleMetadataProvider.mapOracleTriggerTiming(triggerType)).isEqualTo(timing);
        assertThat(OracleMetadataProvider.parseOracleOrientation(triggerType)).isEqualTo(orientation);
    }
}

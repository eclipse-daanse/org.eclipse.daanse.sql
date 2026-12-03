/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.daanse.sql.dialect.db.common.metadata;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import org.junit.jupiter.api.Test;
import org.slf4j.event.EventRecordingLogger;
import org.slf4j.event.SubstituteLoggingEvent;
import org.slf4j.helpers.MessageFormatter;
import org.slf4j.helpers.SubstituteLogger;

class PassedOverTest {

    private static final SQLException NO_RIGHT = new SQLException(
            "ORA-01031: insufficient privileges\nhttps://docs.oracle.com/error-help/db/ora-01031/", "42000", 1031);

    private final Queue<SubstituteLoggingEvent> events = new ConcurrentLinkedQueue<>();
    private final EventRecordingLogger logger = new EventRecordingLogger(
            new SubstituteLogger("test", events, false), events);

    private List<String> lines() {
        return events.stream().map(e -> e.getLevel() + " "
                + MessageFormatter.arrayFormat(e.getMessage(), e.getArgumentArray()).getMessage()).toList();
    }

    @Test
    void aReadOfASchemaSaysWhatTheSnapshotLacks() {
        PassedOver.warn(logger, "synonyms", "SHOP", "its synonyms", NO_RIGHT);

        assertThat(lines()).containsExactly("WARN synonyms: not read in schema SHOP, the snapshot lacks its "
                + "synonyms: ORA-01031: insufficient privileges (SQLState 42000)");
    }

    @Test
    void aReadOfTheDatabaseNamesNoSchema() {
        PassedOver.warn(logger, "users and roles", "its users and roles", NO_RIGHT);

        assertThat(lines()).containsExactly("WARN users and roles: not read, the snapshot lacks its users and "
                + "roles: ORA-01031: insufficient privileges (SQLState 42000)");
    }

    @Test
    void objectByObjectEachIsADebugLineAndTheStepOneWarning() {
        PassedOver.PerObject unread = PassedOver.objects(logger, "triggers", "trigger bodies", "their bodies");
        unread.failed("T1", NO_RIGHT);
        unread.failed("T2", new SQLException("second", "HY000"));
        unread.report("SHOP");

        assertThat(lines()).containsExactly(
                "DEBUG triggers: T1 not read: ORA-01031: insufficient privileges (SQLState 42000)",
                "DEBUG triggers: T2 not read: second (SQLState HY000)",
                "WARN triggers: 2 trigger bodies not read in schema SHOP, the snapshot lacks their bodies: "
                        + "ORA-01031: insufficient privileges (SQLState 42000)");
    }

    @Test
    void aStepWithoutFailuresSaysNothing() {
        PassedOver.objects(logger, "triggers", "trigger bodies", "their bodies").report("SHOP");

        assertThat(events).isEmpty();
    }

    @Test
    void anObjectLeftOutIsAWarningThatSaysWhy() {
        PassedOver.leftOut(logger, "triggers", "SHOP", "V_PEOPLE", "TRG_NESTED",
                "it fires on a nested table column, which the snapshot has no place for", "\"NUMS\"");

        assertThat(lines()).containsExactly("WARN triggers: TRG_NESTED on V_PEOPLE in schema SHOP left out, it fires "
                + "on a nested table column, which the snapshot has no place for: \"NUMS\"");
    }

    @Test
    void aMissingDictionaryTableIsTold() {
        assertThat(PassedOver.noSuchTable(new SQLException("Table 'mysql.role_edges' doesn't exist", "42S02")))
                .isTrue();
        assertThat(PassedOver.noSuchTable(NO_RIGHT)).isFalse();
        assertThat(PassedOver.noSuchTable(new SQLException("no state"))).isFalse();
    }
}

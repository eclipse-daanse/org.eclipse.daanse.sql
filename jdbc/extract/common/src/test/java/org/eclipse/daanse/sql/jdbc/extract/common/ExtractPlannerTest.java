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
package org.eclipse.daanse.sql.jdbc.extract.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.eclipse.daanse.sql.jdbc.extract.common.ExtractPlanner.Assignment;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractPlanner.Budget;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractPlanner.Estimate;
import org.eclipse.daanse.sql.jdbc.extract.common.ExtractPlanner.Plan;
import org.junit.jupiter.api.Test;

class ExtractPlannerTest {

    static final long GB = 1L << 30, MB = 1L << 20;

    /** 16 connections, two parts each: the large table takes most of the 32 parts, the small one gets one. */
    @Test
    void partsFollowTheSizeOfEachSource() {
        Plan plan = ExtractPlanner.plan(List.of(
                new Estimate("facts", 100_000_000, 9 * GB, 8, true),
                new Estimate("stores", 1_000, 100_000, 3, true),
                new Estimate("per store", -1, -1, -1, false)), new Budget(16, 2, 64 * MB));

        Assignment facts = plan.assignments().get(0), stores = plan.assignments().get(1), grouped = plan.assignments().get(2);
        assertThat(plan.connections()).isEqualTo(16);
        assertThat(facts.parts()).isBetween(28, 32);
        assertThat(stores.parts()).as("smaller than one part").isEqualTo(1);
        assertThat(grouped.parts()).as("cannot be split").isEqualTo(1);
    }

    @Test
    void noPartIsSmallerThanTheSmallestPart() {
        Plan plan = ExtractPlanner.plan(List.of(new Estimate("t", 1_000_000, 200 * MB, 8, true)),
                new Budget(64, 2, 64 * MB));

        assertThat(plan.assignments().get(0).parts()).as("200 MB in parts of at least 64 MB").isEqualTo(3);
    }

    @Test
    void withoutStatisticsTheSizeComesFromTheRowsAndColumns() {
        Estimate e = new Estimate("t", 1_000_000, -1, 4, true);

        assertThat(e.rowBytes()).as("eight bytes a column").isEqualTo(32);
        assertThat(e.size()).isEqualTo(32_000_000);
        assertThat(ExtractPlanner.plan(List.of(e), new Budget(4, 2, 64 * MB)).assignments().get(0).parts())
                .as("32 MB is less than one part").isEqualTo(1);
        assertThat(new Estimate("t", -1, -1, -1, false).size()).isEqualTo(-1);
    }
}

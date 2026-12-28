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

import java.nio.file.Path;
import java.time.Duration;

import org.eclipse.daanse.sql.jdbc.extract.common.ExtractProfile.Schedule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExtractProfileTest {

    @TempDir
    Path dir;

    /**
     * Measured best numbers of connections: 28 client against 28 server cores 42, 30 against 42 cores 64, 16 against
     * 42 cores 48 (with platform threads), and a small server keeps the count low.
     */
    @Test
    void theRecommendationFollowsTheServerAndStopsAtThreeTimesTheClient() {
        assertThat(ExtractProfile.recommended(28, 28, 128).connections()).as("28 against 28 cores").isEqualTo(42);
        assertThat(ExtractProfile.recommended(30, 42, 128).connections()).as("30 against 42 cores").isBetween(60, 64);
        assertThat(ExtractProfile.recommended(16, 42, 128).connections()).as("16 against 42 cores").isEqualTo(48);
        assertThat(ExtractProfile.recommended(48, 8, 128).connections()).as("a small server").isEqualTo(12);
        assertThat(ExtractProfile.recommended(72, 72, 64).connections()).as("the database allows 64").isEqualTo(64);
        assertThat(ExtractProfile.recommended(1, 1, 8).connections()).isEqualTo(2);
    }

    /** Measured: virtual threads gain where the client has fewer cores than two thirds of the connections. */
    @Test
    void virtualThreadsWhereTheClientIsTheLimit() {
        assertThat(ExtractProfile.recommended(28, 28, 128).virtualThreads()).as("42 connections on 28 cores").isFalse();
        assertThat(ExtractProfile.recommended(16, 42, 128).virtualThreads()).as("48 connections on 16 cores").isTrue();
        assertThat(ExtractProfile.recommended(48, 8, 128).virtualThreads()).isFalse();
    }

    /** Measured: large fetches for few connections, small ones for many. */
    @Test
    void theFetchSizeFallsWithTheConnections() {
        assertThat(ExtractProfile.recommended(8, 8, 128).fetchSize()).as("12 connections").isEqualTo(50_000);
        assertThat(ExtractProfile.recommended(20, 20, 128).fetchSize()).as("30 connections").isEqualTo(10_000);
        assertThat(ExtractProfile.recommended(28, 28, 128).fetchSize()).as("42 connections").isEqualTo(2_000);
        assertThat(ExtractProfile.recommended(28, 28, 128).schedule()).isEqualTo(Schedule.LARGEST_FIRST);
    }

    @Test
    void aFetchSizeNotSetFollowsTheConnectionsOneSetStays() {
        ExtractProfile p = ExtractProfile.recommended(8, 8, 128);

        assertThat(p.toBuilder().connections(40).build().fetchSize()).isEqualTo(2_000);
        assertThat(p.toBuilder().fetchSize(7_000).connections(40).build().fetchSize()).isEqualTo(7_000);
    }

    @Test
    void aSavedProfileLoadsAgainAndGivesItsOptions() throws Exception {
        ExtractProfile p = ExtractProfile.recommended(64, 64, 64).toBuilder().fetchSize(2_000).virtualThreads(true)
                .schedule(Schedule.INTERLEAVED).queryTimeout(Duration.ofMinutes(30)).note("measured against a test")
                .build();
        p.save(dir.resolve("p.properties"));
        ExtractProfile back = ExtractProfile.load(dir.resolve("p.properties"));

        assertThat(back).isEqualTo(p);
        assertThat(back.readOptions().parallelism()).isEqualTo(64);
        assertThat(back.readOptions().virtualThreads()).isTrue();
        assertThat(back.readOptions().queryTimeout()).isEqualTo(Duration.ofMinutes(30));
        assertThat(back.extractOptions().fetchSize()).isEqualTo(2_000);
        assertThat(back.extractOptions().parts()).isEqualTo(128);
        assertThat(back.extractOptions().interleave()).isTrue();
        assertThat(back.budget().connections()).isEqualTo(64);
        assertThat(back.budget().partsPerConnection()).isEqualTo(2);
    }
}

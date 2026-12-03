/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.daanse.sql.dialect.db.consistencytest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.JDBCType;
import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.eclipse.daanse.sql.dialect.db.duckdb.metadata.DuckDbMetadataProvider;
import org.eclipse.daanse.sql.dialect.db.h2.metadata.H2MetadataProvider;
import org.eclipse.daanse.sql.dialect.db.mariadb.metadata.MariaDbMetadataProvider;
import org.eclipse.daanse.sql.dialect.db.mssqlserver.metadata.MicrosoftSqlServerMetadataProvider;
import org.eclipse.daanse.sql.dialect.db.mysql.metadata.MySqlMetadataProvider;
import org.eclipse.daanse.sql.dialect.db.oracle.metadata.OracleMetadataProvider;
import org.eclipse.daanse.sql.dialect.db.postgresql.metadata.PostgreSqlMetadataProvider;
import org.eclipse.daanse.sql.jdbc.api.MetadataProvider;
import org.eclipse.daanse.sql.jdbc.api.MetadataScope;
import org.junit.jupiter.api.Test;

/**
 * The type codes each provider knows of its driver: those of {@code oracle.jdbc.OracleTypes} outside
 * {@link Types} for Oracle, those SQL Server's driver reports in its metadata for SQL Server, none for
 * every other provider.
 */
class ProviderTypeCodesTest {

    private static final Map<Integer, JDBCType> ORACLE = Map.ofEntries(
            Map.entry(-100, JDBCType.TIMESTAMP),
            Map.entry(-101, JDBCType.TIMESTAMP_WITH_TIMEZONE),
            Map.entry(-102, JDBCType.TIMESTAMP_WITH_TIMEZONE),
            Map.entry(-103, JDBCType.OTHER),
            Map.entry(-104, JDBCType.OTHER),
            Map.entry(-105, JDBCType.OTHER),
            Map.entry(-106, JDBCType.OTHER),
            Map.entry(-107, JDBCType.OTHER),
            Map.entry(-108, JDBCType.OTHER),
            Map.entry(-109, JDBCType.OTHER),
            Map.entry(-10, JDBCType.REF_CURSOR),
            Map.entry(-13, JDBCType.OTHER),
            Map.entry(-14, JDBCType.OTHER),
            Map.entry(100, JDBCType.REAL),
            Map.entry(101, JDBCType.DOUBLE),
            Map.entry(252, JDBCType.BOOLEAN),
            Map.entry(999, JDBCType.CHAR),
            Map.entry(2007, JDBCType.OTHER),
            Map.entry(2008, JDBCType.STRUCT),
            Map.entry(2016, JDBCType.OTHER));

    private static final Map<Integer, JDBCType> SQL_SERVER = Map.of(
            -150, JDBCType.OTHER,
            -153, JDBCType.STRUCT,
            -155, JDBCType.TIMESTAMP_WITH_TIMEZONE,
            -156, JDBCType.OTHER,
            -157, JDBCType.OTHER);

    @Test
    void oraclesOwnCodes() {
        MetadataProvider provider = new OracleMetadataProvider();
        ORACLE.forEach((code, type) -> assertThat(provider.jdbcTypeOf(code)).as("code %d", code).contains(type));
        assertThat(knownCodes(provider)).isEqualTo(ORACLE.keySet());
        assertThat(provider.withScope(MetadataScope.USER).jdbcTypeOf(-101))
                .contains(JDBCType.TIMESTAMP_WITH_TIMEZONE);
    }

    @Test
    void sqlServersOwnCodes() {
        MetadataProvider provider = new MicrosoftSqlServerMetadataProvider();
        SQL_SERVER.forEach((code, type) -> assertThat(provider.jdbcTypeOf(code)).as("code %d", code).contains(type));
        assertThat(knownCodes(provider)).isEqualTo(SQL_SERVER.keySet());
        assertThat(provider.withScope(MetadataScope.USER).jdbcTypeOf(-155))
                .contains(JDBCType.TIMESTAMP_WITH_TIMEZONE);
    }

    /** The code of one driver means nothing to another: Oracle's BINARY_FLOAT is no type of SQL Server's. */
    @Test
    void theCodesOfOneDriverAreNotAnothers() {
        assertThat(new MicrosoftSqlServerMetadataProvider().jdbcTypeOf(100)).isEmpty();
        assertThat(new OracleMetadataProvider().jdbcTypeOf(-155)).isEmpty();
    }

    /** Every other provider, and a provider that does not say, knows no code of its own. */
    @Test
    void theOtherProvidersKnowNone() {
        List<MetadataProvider> others = List.of(new H2MetadataProvider(), new PostgreSqlMetadataProvider(),
                new MariaDbMetadataProvider(), new MySqlMetadataProvider(), new DuckDbMetadataProvider(),
                MetadataProvider.EMPTY);
        List<Integer> codes = Stream.concat(ORACLE.keySet().stream(), SQL_SERVER.keySet().stream()).toList();
        for (MetadataProvider provider : others) {
            for (int code : codes) {
                assertThat(provider.jdbcTypeOf(code)).as("code %d of %s", code, provider).isEmpty();
            }
        }
    }

    /** By asking the lookup; every driver's codes lie well within the range searched. */
    private static Set<Integer> knownCodes(MetadataProvider provider) {
        return IntStream.rangeClosed(-10_000, 10_000).filter(code -> provider.jdbcTypeOf(code).isPresent()).boxed()
                .collect(Collectors.toSet());
    }

    /** No code of a driver's own is one of {@link Types}, which it would shadow. */
    @Test
    void noOwnCodeIsAStandardOne() {
        Stream.concat(ORACLE.keySet().stream(), SQL_SERVER.keySet().stream())
                .forEach(code -> assertThatThrownBy(() -> JDBCType.valueOf(code)).as("code %d", code)
                        .isInstanceOf(IllegalArgumentException.class));
    }
}

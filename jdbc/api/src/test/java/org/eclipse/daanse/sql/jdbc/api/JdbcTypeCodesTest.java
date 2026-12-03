/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.daanse.sql.jdbc.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.JDBCType;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * A code of {@link Types} is its JDBC type, any other is the provider's to know, and a code nobody
 * knows is {@link JDBCType#OTHER}.
 */
class JdbcTypeCodesTest {

    /** A provider that knows the code {@code -4242} and notes every code it is asked for. */
    private static final class Asked implements MetadataProvider {

        private final List<Integer> codes = new ArrayList<>();

        @Override
        public Optional<JDBCType> jdbcTypeOf(int vendorTypeCode) {
            codes.add(vendorTypeCode);
            return switch (vendorTypeCode) {
            case -4242 -> Optional.of(JDBCType.TIMESTAMP_WITH_TIMEZONE);
            case -4243 -> Optional.of(JDBCType.OTHER);
            // would shadow VARCHAR, if it were asked
            case Types.VARCHAR -> Optional.of(JDBCType.CLOB);
            default -> Optional.empty();
            };
        }
    }

    @Test
    void theStandardCodesWithoutAProvider() {
        JdbcTypeCodes codes = JdbcTypeCodes.of(MetadataProvider.EMPTY, "H2");
        for (JDBCType type : JDBCType.values()) {
            assertThat(codes.find(type.getVendorTypeNumber())).as("%s", type).contains(type);
        }
    }

    /** The provider is not asked for a code of {@link Types}, so it cannot change its meaning. */
    @Test
    void theProviderIsAskedOnlyForCodesOutsideTheStandard() {
        Asked provider = new Asked();
        JdbcTypeCodes codes = JdbcTypeCodes.of(provider, "Some");
        for (JDBCType type : JDBCType.values()) {
            assertThat(codes.find(type.getVendorTypeNumber())).as("%s", type).contains(type);
        }
        assertThat(codes.jdbcType(Types.VARCHAR, "VARCHAR2", "T", "C")).isEqualTo(JDBCType.VARCHAR);
        assertThat(provider.codes).isEmpty();
    }

    @Test
    void aCodeTheProviderKnowsIsItsType() {
        Asked provider = new Asked();
        JdbcTypeCodes codes = JdbcTypeCodes.of(provider, "Some");
        assertThat(codes.find(-4242)).contains(JDBCType.TIMESTAMP_WITH_TIMEZONE);
        assertThat(codes.jdbcType(-4242, "TIMESTAMP WITH TIME ZONE", "T", "C"))
                .isEqualTo(JDBCType.TIMESTAMP_WITH_TIMEZONE);
        assertThat(codes.jdbcType(-4243, "INTERVAL")).isEqualTo(JDBCType.OTHER);
        assertThat(provider.codes).containsExactly(-4242, -4242, -4243);
    }

    @Test
    void aCodeNobodyKnowsIsOther() {
        JdbcTypeCodes codes = JdbcTypeCodes.of(new Asked(), "Some");
        assertThat(codes.find(-4711)).isEmpty();
        assertThat(codes.jdbcType(-4711, "SOMETHING")).isEqualTo(JDBCType.OTHER);
        assertThat(codes.jdbcType(-4711, "SOMETHING", "T", "C")).isEqualTo(JDBCType.OTHER);
        assertThat(codes.jdbcType(-4711, "SOMETHING", "T", "D")).isEqualTo(JDBCType.OTHER);
    }

    /** Without a provider that knows it, the code of a driver of its own is unknown. */
    @Test
    void aVendorCodeWithoutItsProviderIsOther() {
        JdbcTypeCodes codes = JdbcTypeCodes.of(MetadataProvider.EMPTY, "Some");
        assertThat(MetadataProvider.EMPTY.jdbcTypeOf(-4242)).isEmpty();
        assertThat(codes.find(-4242)).isEmpty();
        assertThat(codes.jdbcType(-4242, "TIMESTAMP WITH TIME ZONE", "T", "C")).isEqualTo(JDBCType.OTHER);
    }
}

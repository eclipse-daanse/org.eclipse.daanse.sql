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

import java.util.stream.Stream;

import org.eclipse.daanse.sql.dialect.api.Dialect;
import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.db.clickhouse.ClickHouseDialect;
import org.eclipse.daanse.sql.dialect.db.common.AnsiDialect;
import org.eclipse.daanse.sql.dialect.db.derby.DerbyDialect;
import org.eclipse.daanse.sql.dialect.db.duckdb.DuckDbDialect;
import org.eclipse.daanse.sql.dialect.db.h2.H2Dialect;
import org.eclipse.daanse.sql.dialect.db.hive.HiveDialect;
import org.eclipse.daanse.sql.dialect.db.impala.ImpalaDialect;
import org.eclipse.daanse.sql.dialect.db.mariadb.MariaDBDialect;
import org.eclipse.daanse.sql.dialect.db.mssqlserver.MicrosoftSqlServerDialect;
import org.eclipse.daanse.sql.dialect.db.mysql.MySqlDialect;
import org.eclipse.daanse.sql.dialect.db.oracle.OracleDialect;
import org.eclipse.daanse.sql.dialect.db.postgresql.PostgreSqlDialect;
import org.eclipse.daanse.sql.dialect.db.sqlite.SqliteDialect;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Which dialects grant a user like a role: PostgreSQL, where a user is a role that may log in, and MySQL from 8.0,
 * where users and roles are accounts alike. The others grant roles only.
 */
class UserAsRoleTest {

    static Stream<Arguments> dialects() {
        return Stream.of(of("postgresql", new PostgreSqlDialect(), true),
                of("mysql", new MySqlDialect(), true),
                of("mysql 5.7", new MySqlDialect(version(5, 7)), false),
                of("mariadb", new MariaDBDialect(), false),
                of("oracle", new OracleDialect(), false),
                of("mssql", new MicrosoftSqlServerDialect(), false),
                of("h2", new H2Dialect(), false),
                of("clickhouse", new ClickHouseDialect(), false),
                of("derby", new DerbyDialect(), false),
                of("hive", new HiveDialect(), false),
                of("impala", new ImpalaDialect(), false),
                of("ansi", new AnsiDialect(), false),
                of("duckdb", new DuckDbDialect(), false),
                of("sqlite", new SqliteDialect(), false));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("dialects")
    void grantsAUserLikeARole(Dialect dialect, boolean expected) {
        assertThat(dialect.ddlGenerator().supportsUserAsRole()).as("supportsUserAsRole").isEqualTo(expected);
    }

    private static Arguments of(String name, Dialect dialect, boolean expected) {
        return Arguments.of(Named.of(name, dialect), expected);
    }

    private static DialectInitData version(int major, int minor) {
        return DialectInitData.ansiDefaults().withVersion(major, minor);
    }
}

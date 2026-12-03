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

import java.util.List;
import java.util.Locale;
import java.util.ServiceLoader;

import org.eclipse.daanse.sql.dialect.api.DialectFactories;
import org.eclipse.daanse.sql.dialect.api.DialectFactory;
import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Each database module names its dialect factory for {@link ServiceLoader}, and each factory claims
 * the product name its JDBC driver reports and no other.
 */
class DialectFactoriesTest {

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "ClickHouse, ClickHouseDialectFactory, clickhouse", "Apache Derby, DerbyDialectFactory, derby",
            "DuckDB, DuckDbDialectFactory, duckdb", "H2, H2DialectFactory, h2",
            "Apache Hive, HiveDialectFactory, hive", "Impala, ImpalaDialectFactory, impala",
            "MariaDB, MariaDBDialectFactory, mariadb",
            "Microsoft SQL Server, MicrosoftSqlServerDialectFactory, mssqlserver",
            "MySQL, MySqlDialectFactory, mysql", "Oracle, OracleDialectFactory, oracle",
            "PostgreSQL, PostgreSqlDialectFactory, postgresql", "SQLite, SqliteDialectFactory, sqlite" })
    void theFactoryOfAProductIsFoundByItsName(String product, String factoryClass, String module) {
        DialectFactory factory = DialectFactories.forProductName(product).orElseThrow();

        assertThat(factory.getClass().getSimpleName()).isEqualTo(factoryClass);
        assertThat(factory.getClass().getPackageName()).isEqualTo("org.eclipse.daanse.sql.dialect.db." + module);
        assertThat(DialectFactories.forProductName(product.toUpperCase(Locale.ROOT)).orElseThrow())
                .isInstanceOf(factory.getClass());
        List<DialectFactory> claiming = ServiceLoader.load(DialectFactory.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(f -> f.supports(product))
                .toList();
        assertThat(claiming).as("factories claiming %s", product).hasSize(1);
    }

    @Test
    void everyFactoryOfTheClassPathIsFound() {
        assertThat(ServiceLoader.load(DialectFactory.class).stream().map(p -> p.type().getSimpleName()))
                .containsExactlyInAnyOrder("ClickHouseDialectFactory", "DerbyDialectFactory", "DuckDbDialectFactory",
                        "H2DialectFactory", "HiveDialectFactory", "ImpalaDialectFactory", "MariaDBDialectFactory",
                        "MicrosoftSqlServerDialectFactory", "MySqlDialectFactory", "OracleDialectFactory",
                        "PostgreSqlDialectFactory", "SqliteDialectFactory");
    }

    @Test
    void aProductNoFactoryServesHasNone() {
        assertThat(DialectFactories.forProductName("no such database")).isEmpty();
        assertThat(DialectFactories.forProductName(null)).isEmpty();
    }

    @Test
    void theFoundFactoryMakesTheDialectOfItsDatabase() {
        assertThat(DialectFactories.forProductName("Oracle").orElseThrow()
                .createDialect(DialectInitData.ansiDefaults()).name()).isEqualTo("oracle");
    }
}

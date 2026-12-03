/*
* Copyright (c) 2026 Contributors to the Eclipse Foundation.
*
* This program and the accompanying materials are made
* available under the terms of the Eclipse Public License 2.0
* which is available at https://www.eclipse.org/legal/epl-2.0/
*
* SPDX-License-Identifier: EPL-2.0
*/
package org.eclipse.daanse.sql.dialect.db.mssqlserver.metadata;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import org.eclipse.daanse.sql.dialect.db.testsupport.MetadataScopeContract;
import org.eclipse.daanse.sql.jdbc.api.MetadataProvider;
import org.eclipse.daanse.sql.jdbc.api.MetadataScope;
import org.eclipse.daanse.sql.jdbc.api.meta.StructureInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.testcontainers.containers.MSSQLServerContainer;

/**
 * The scopes on SQL Server, in a container, in a database of their own. {@code sa} creates the
 * objects and reads in {@link MetadataScope#DATABASE}; the database shows {@code clerk} only what
 * it owns or holds a right on. {@code viewer}, which holds {@code VIEW DEFINITION} on the database
 * and nothing else, reads the whole database too. A password must not hold the name of its login.
 */
@EnabledIfSystemProperty(named = "integration.docker", matches = "true")
class MsSqlMetadataScopeTest extends MetadataScopeContract {

    @SuppressWarnings("resource")
    private final MSSQLServerContainer<?> container = new MSSQLServerContainer<>(
            "mcr.microsoft.com/mssql/server:2022-latest").acceptLicense();

    @Override
    protected void start() throws SQLException {
        container.start();
        try (Connection master = DriverManager.getConnection(container.getJdbcUrl(), container.getUsername(),
                container.getPassword()); Statement statement = master.createStatement()) {
            statement.execute("CREATE DATABASE scope");
        }
    }

    @Override
    protected void stop() {
        container.stop();
    }

    private String url() {
        return container.getJdbcUrl() + ";databaseName=scope";
    }

    @Override
    protected Connection admin() throws SQLException {
        return DriverManager.getConnection(url(), container.getUsername(), container.getPassword());
    }

    @Override
    protected Connection clerk() throws SQLException {
        return DriverManager.getConnection(url(), "clerk", "Kontor!Pass123");
    }

    @Override
    protected List<String> fixture() {
        return List.of("CREATE SCHEMA shop", "CREATE SCHEMA stock", "CREATE SCHEMA hidden",
                "CREATE TABLE shop.orders (id INT PRIMARY KEY, qty INT)",
                "CREATE TABLE stock.product (id INT PRIMARY KEY)",
                "CREATE TABLE stock.secret (id INT PRIMARY KEY)",
                "CREATE TABLE hidden.t (id INT PRIMARY KEY)",
                "CREATE FUNCTION stock.f() RETURNS INT AS BEGIN RETURN 1 END",
                "CREATE ROLE r_reader", "CREATE ROLE r_other",
                "GRANT SELECT ON shop.orders TO r_reader", "GRANT SELECT ON stock.product TO r_reader",
                "GRANT SELECT ON stock.secret TO r_other",
                "CREATE LOGIN clerk WITH PASSWORD = 'Kontor!Pass123', CHECK_POLICY = OFF",
                "CREATE USER clerk FOR LOGIN clerk", "ALTER ROLE r_reader ADD MEMBER clerk",
                "GRANT UPDATE (qty) ON shop.orders TO clerk", "GRANT EXECUTE ON stock.f TO clerk",
                "CREATE LOGIN other WITH PASSWORD = 'Fremd!Pass123', CHECK_POLICY = OFF",
                "CREATE USER other FOR LOGIN other", "ALTER ROLE r_other ADD MEMBER other",
                "CREATE LOGIN viewer WITH PASSWORD = 'Schauen!Pass123', CHECK_POLICY = OFF",
                "CREATE USER viewer FOR LOGIN viewer", "GRANT VIEW DEFINITION TO viewer");
    }

    @Override
    protected List<String> grantTheHiddenTable() {
        return List.of("GRANT SELECT ON hidden.t TO clerk");
    }

    @Override
    protected List<String> revokeTheHiddenTable() {
        return List.of("REVOKE SELECT ON hidden.t FROM clerk");
    }

    @Override
    protected MetadataProvider provider(MetadataScope scope) {
        return new MicrosoftSqlServerMetadataProvider(scope);
    }

    /**
     * A user that holds {@code VIEW DEFINITION} on the database and no right on any object reads
     * every object, principal, membership and grant.
     */
    @Test
    void databaseScopeWithViewDefinition() throws SQLException {
        try (Connection viewer = DriverManager.getConnection(url(), "viewer", "Schauen!Pass123")) {
            StructureInfo structure = snapshot(viewer, MetadataScope.DATABASE);

            assertThat(structure.scope()).isEqualTo(MetadataScope.DATABASE);
            assertThat(tables(structure)).containsExactlyInAnyOrder("shop.orders", "stock.product", "stock.secret",
                    "hidden.t");
            assertThat(schemas(structure)).contains("shop", "stock", "hidden");
            assertThat(principals(structure)).contains("r_reader", "r_other", "clerk", "other");
            assertThat(memberships(structure)).contains("clerk > r_reader", "other > r_other");
            assertThat(tableGrants(structure)).contains("r_other select stock.secret");
            assertThat(columnGrants(structure)).contains("clerk update shop.orders.qty");
            assertThat(routineGrants(structure)).contains("clerk execute stock.f");
        }
    }

    @Test
    void aGrantOnARoutineIsNoTableGrant() throws SQLException {
        try (Connection admin = admin()) {
            StructureInfo structure = snapshot(admin, MetadataScope.DATABASE);

            assertThat(tableGrants(structure)).noneMatch(grant -> grant.endsWith("stock.f"));
        }
    }
}

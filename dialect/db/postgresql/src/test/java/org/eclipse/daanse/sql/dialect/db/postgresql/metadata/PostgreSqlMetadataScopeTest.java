/*
* Copyright (c) 2026 Contributors to the Eclipse Foundation.
*
* This program and the accompanying materials are made
* available under the terms of the Eclipse Public License 2.0
* which is available at https://www.eclipse.org/legal/epl-2.0/
*
* SPDX-License-Identifier: EPL-2.0
*/
package org.eclipse.daanse.sql.dialect.db.postgresql.metadata;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.daanse.sql.dialect.db.testsupport.MetadataScopeContract;
import org.eclipse.daanse.sql.jdbc.api.MetadataProvider;
import org.eclipse.daanse.sql.jdbc.api.MetadataScope;
import org.eclipse.daanse.sql.jdbc.api.meta.StructureInfo;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * The scopes on PostgreSQL, in a container. The container's user, a superuser, creates the objects
 * and reads in {@link MetadataScope#DATABASE}. The system catalog shows every object and every grant
 * to every user, so {@code clerk} reads the whole database too where it asks for it; in
 * {@link MetadataScope#USER} it reads what {@code information_schema} would show it.
 */
@EnabledIfSystemProperty(named = "integration.docker", matches = "true")
class PostgreSqlMetadataScopeTest extends MetadataScopeContract {

    @SuppressWarnings("resource")
    private final PostgreSQLContainer<?> container = new PostgreSQLContainer<>("postgres:16-alpine");

    @Override
    protected void start() {
        container.start();
    }

    @Override
    protected void stop() {
        container.stop();
    }

    @Override
    protected Connection admin() throws SQLException {
        return DriverManager.getConnection(container.getJdbcUrl(), container.getUsername(), container.getPassword());
    }

    @Override
    protected Connection clerk() throws SQLException {
        return DriverManager.getConnection(container.getJdbcUrl(), "clerk", "clerk");
    }

    @Override
    protected List<String> fixture() {
        return List.of("CREATE SCHEMA shop", "CREATE SCHEMA stock", "CREATE SCHEMA hidden",
                "CREATE TABLE shop.orders (id INT PRIMARY KEY, qty INT)",
                "CREATE TABLE stock.product (id INT PRIMARY KEY)",
                "CREATE TABLE stock.secret (id INT PRIMARY KEY)",
                "CREATE TABLE hidden.t (id INT PRIMARY KEY)",
                "CREATE FUNCTION stock.f() RETURNS INT LANGUAGE SQL AS 'SELECT 1'",
                "REVOKE EXECUTE ON FUNCTION stock.f() FROM PUBLIC",
                "CREATE ROLE r_reader", "CREATE ROLE r_other",
                "GRANT USAGE ON SCHEMA shop, stock TO r_reader",
                "GRANT SELECT ON shop.orders, stock.product TO r_reader",
                "GRANT USAGE ON SCHEMA stock TO r_other", "GRANT SELECT ON stock.secret TO r_other",
                "CREATE ROLE clerk LOGIN PASSWORD 'clerk'", "GRANT r_reader TO clerk",
                "GRANT UPDATE (qty) ON shop.orders TO clerk", "GRANT EXECUTE ON FUNCTION stock.f() TO clerk",
                "CREATE ROLE other LOGIN PASSWORD 'other'", "GRANT r_other TO other");
    }

    @Override
    protected List<String> grantTheHiddenTable() {
        return List.of("GRANT USAGE ON SCHEMA hidden TO clerk", "GRANT SELECT ON hidden.t TO clerk");
    }

    @Override
    protected List<String> revokeTheHiddenTable() {
        return List.of("REVOKE SELECT ON hidden.t FROM clerk", "REVOKE USAGE ON SCHEMA hidden FROM clerk");
    }

    @Override
    protected MetadataProvider provider(MetadataScope scope) {
        return new PostgreSqlMetadataProvider(scope);
    }

    @Override
    protected boolean everyReaderMayReadTheDatabase() {
        return true;
    }

    @Test
    void everyReaderMayReadDatabaseScope() throws SQLException {
        MetadataProvider database = provider(MetadataScope.DATABASE);
        try (Connection clerk = clerk()) {
            assertThat(database.effectiveScope(clerk)).isEqualTo(MetadataScope.DATABASE);
        }
        assertThat(database.scopeRequirement()).isEqualTo("none");
    }

    /**
     * A grant on a column is one row, of the column; the grant on its table is not repeated for each
     * column, as {@code information_schema.column_privileges} repeats it.
     */
    @Test
    void columnGrantIsOneRowNotExpanded() throws SQLException {
        try (Connection admin = admin()) {
            StructureInfo structure = snapshot(admin, MetadataScope.DATABASE);

            assertThat(columnGrants(structure)).containsExactly("clerk update shop.orders.qty");
        }
    }

    /** A foreign key into a table the user may not see is not read; one into a visible table is. */
    @Test
    void aForeignKeyIntoAnInvisibleTableIsNotRead() throws SQLException {
        run(List.of("CREATE TABLE shop.lines (id INT PRIMARY KEY, orders_id INT REFERENCES shop.orders (id),"
                + " secret_id INT REFERENCES stock.secret (id))", "GRANT SELECT ON shop.lines TO r_reader"));
        try (Connection clerk = clerk()) {
            StructureInfo structure = snapshot(clerk, MetadataScope.USER);

            assertThat(structure.importedKeys())
                    .filteredOn(key -> key.foreignKeyColumn().table().map(t -> t.name().equals("lines")).orElse(false))
                    .extracting(key -> key.primaryKeyColumn().table().orElseThrow().name()).containsExactly("orders");
        } finally {
            run(List.of("DROP TABLE shop.lines"));
        }
    }

    /**
     * {@code PUBLIC} may execute a routine unless revoked, so the user sees every such routine of a
     * schema it may use, and none of a schema it may not.
     */
    @Test
    void aRoutineOfAUsableSchemaIsVisibleThroughPublic() throws SQLException {
        run(List.of("CREATE FUNCTION shop.g() RETURNS INT LANGUAGE SQL AS 'SELECT 2'",
                "CREATE FUNCTION hidden.h() RETURNS INT LANGUAGE SQL AS 'SELECT 3'"));
        try (Connection clerk = clerk()) {
            StructureInfo structure = snapshot(clerk, MetadataScope.USER);

            assertThat(routines(structure)).contains("shop.g", "stock.f").doesNotContain("hidden.h");
        } finally {
            run(List.of("DROP FUNCTION shop.g()", "DROP FUNCTION hidden.h()"));
        }
    }

    @Test
    void ownerSeesItsOwnTablesWithoutGrants() throws SQLException {
        run(List.of("CREATE ROLE keeper LOGIN PASSWORD 'keeper'", "CREATE SCHEMA own AUTHORIZATION keeper",
                "CREATE TABLE own.mine (id INT PRIMARY KEY)", "ALTER TABLE own.mine OWNER TO keeper"));
        try (Connection keeper = DriverManager.getConnection(container.getJdbcUrl(), "keeper", "keeper")) {
            StructureInfo structure = snapshot(keeper, MetadataScope.USER);

            assertThat(structure.schemas()).extracting(SchemaReference::name).contains("own")
                    .doesNotContain("shop", "stock", "hidden");
            Set<String> tables = new TreeSet<>();
            structure.tables().stream().filter(t -> "TABLE".equals(t.table().type()))
                    .filter(t -> t.table().schema().map(s -> s.name().equals("own")).orElse(false))
                    .forEach(t -> tables.add(t.table().name().toLowerCase(Locale.ROOT)));
            assertThat(tables).containsExactly("mine");
            assertThat(structure.tablePrivileges()).noneMatch(p -> p.table().name().equals("mine"));
        } finally {
            run(List.of("DROP SCHEMA own CASCADE", "DROP ROLE keeper"));
        }
    }
}

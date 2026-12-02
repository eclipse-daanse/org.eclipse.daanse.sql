/*
* Copyright (c) 2026 Contributors to the Eclipse Foundation.
*
* This program and the accompanying materials are made
* available under the terms of the Eclipse Public License 2.0
* which is available at https://www.eclipse.org/legal/epl-2.0/
*
* SPDX-License-Identifier: EPL-2.0
*/
package org.eclipse.daanse.sql.jdbc.impl.scope;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.daanse.sql.jdbc.api.MetadataProvider;
import org.eclipse.daanse.sql.jdbc.api.MetadataScope;
import org.eclipse.daanse.sql.jdbc.api.MetadataScopeException;
import org.eclipse.daanse.sql.jdbc.api.meta.StructureInfo;
import org.eclipse.daanse.sql.jdbc.impl.DatabaseServiceImpl;
import org.eclipse.daanse.sql.model.schema.CatalogReference;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;

/**
 * A database read in both scopes, the same way on every database. Each database gets the same
 * objects, created by its administrator:
 *
 * <pre>
 * shop.orders (id, qty)     stock.product     stock.secret     hidden.t     function stock.f
 * role r_reader             SELECT on shop.orders and stock.product
 * role r_other              SELECT on stock.secret
 * user clerk                member of r_reader, UPDATE (qty) on shop.orders, EXECUTE on stock.f
 * user other                member of r_other
 * </pre>
 *
 * The administrator reads everything in {@link MetadataScope#DATABASE}; {@code clerk} reads in
 * {@link MetadataScope#USER} what it may see: the orders and the products, the function, the role
 * it holds, its membership and the grants that concern it; not the secret, not the hidden schema,
 * not {@code r_other} and its member. Asked for {@link MetadataScope#DATABASE}, {@code clerk} gets
 * the whole snapshot in {@link MetadataScope#USER}, where the database keeps the catalog from it.
 * <p>
 * A subclass starts the database and says how it differs: the statements of the objects, the
 * connections and what the database lacks. Names are compared without regard to case, as databases
 * fold them.
 */
@TestInstance(Lifecycle.PER_CLASS)
abstract class MetadataScopeContract {

    /** The schemas of the objects. */
    private static final Set<String> SCHEMAS = Set.of("shop", "stock", "hidden");

    private StructureInfo database;
    private StructureInfo user;
    private StructureInfo fallback;
    private List<String> userStatements;

    protected abstract void start() throws Exception;

    protected void stop() throws Exception {
    }

    /** A new connection of the administrator, who creates the objects and reads everything. */
    protected abstract Connection admin() throws SQLException;

    protected abstract Connection clerk() throws SQLException;

    /** The statements that create the objects, run by the administrator. */
    protected abstract List<String> fixture();

    /** The statements that grant {@code clerk} reading {@code hidden.t}, run by the administrator. */
    protected abstract List<String> grantTheHiddenTable();

    protected abstract List<String> revokeTheHiddenTable();

    protected abstract MetadataProvider provider(MetadataScope scope);

    /** Whether every user may read the whole catalog, so that no reader falls back. */
    protected boolean everyReaderMayReadTheDatabase() {
        return false;
    }

    /** Whether every user is a schema, so that {@code clerk} sees the name of the hidden schema. */
    protected boolean everyUserIsASchema() {
        return false;
    }

    /**
     * What a statement read in {@link MetadataScope#USER} must not name: the views or tables only an
     * administrator may read. Empty where both scopes read the same catalog views.
     */
    protected List<String> catalogOfTheAdministrator() {
        return List.of();
    }

    @BeforeAll
    void setUp() throws Exception {
        start();
        run(fixture());
        try (Connection admin = admin()) {
            database = snapshot(admin, MetadataScope.DATABASE);
        }
        try (Connection clerk = clerk()) {
            Recorder recorder = new Recorder(clerk);
            user = snapshot(recorder.connection(), MetadataScope.USER);
            userStatements = recorder.statements;
        }
        try (Connection clerk = clerk()) {
            fallback = snapshot(clerk, MetadataScope.DATABASE);
        }
    }

    @AfterAll
    void tearDown() throws Exception {
        stop();
    }

    @Test
    void databaseScopeHoldsEverything() {
        assertThat(database.requestedScope()).isEqualTo(MetadataScope.DATABASE);
        assertThat(database.scope()).isEqualTo(MetadataScope.DATABASE);
        assertThat(tables(database)).containsExactlyInAnyOrder("shop.orders", "stock.product", "stock.secret",
                "hidden.t");
        assertThat(schemas(database)).contains("shop", "stock", "hidden");
        assertThat(routines(database)).contains("stock.f");
        assertThat(principals(database)).contains("r_reader", "r_other", "clerk", "other");
        assertThat(memberships(database)).contains("clerk > r_reader", "other > r_other");
        assertThat(tableGrants(database)).contains("r_reader select shop.orders", "r_reader select stock.product",
                "r_other select stock.secret");
        assertThat(columnGrants(database)).contains("clerk update shop.orders.qty");
        assertThat(routineGrants(database)).contains("clerk execute stock.f");
    }

    @Test
    void userScopeHoldsWhatTheUserMaySee() {
        assertThat(user.requestedScope()).isEqualTo(MetadataScope.USER);
        assertThat(user.scope()).isEqualTo(MetadataScope.USER);
        assertThat(tables(user)).containsExactlyInAnyOrder("shop.orders", "stock.product");
        assertThat(schemas(user)).contains("shop", "stock");
        if (!everyUserIsASchema()) {
            assertThat(schemas(user)).doesNotContain("hidden");
        }
        assertThat(routines(user)).contains("stock.f");
        assertThat(principals(user)).contains("r_reader").doesNotContain("r_other");
        assertThat(memberships(user)).contains("clerk > r_reader")
                .noneMatch(m -> m.startsWith("other ") || m.endsWith(" r_other"));
        assertThat(tableGrants(user)).contains("r_reader select shop.orders", "r_reader select stock.product")
                .noneMatch(g -> g.endsWith("stock.secret") || g.contains("r_other"));
        assertThat(columnGrants(user)).contains("clerk update shop.orders.qty");
        assertThat(routineGrants(user)).contains("clerk execute stock.f");
    }

    /**
     * A user without the right to read the whole catalog, asked for {@link MetadataScope#DATABASE},
     * gets the snapshot of {@link MetadataScope#USER}, whole, and is told so. Where every user may
     * read the catalog, it gets {@link MetadataScope#DATABASE}, the secret and the hidden table too.
     */
    @Test
    void databaseScopeFallsBackForAPlainUser() {
        assertThat(fallback.requestedScope()).isEqualTo(MetadataScope.DATABASE);
        if (everyReaderMayReadTheDatabase()) {
            assertThat(fallback.scope()).isEqualTo(MetadataScope.DATABASE);
            assertThat(tables(fallback)).contains("stock.secret", "hidden.t");
            return;
        }
        assertThat(fallback.scope()).isEqualTo(MetadataScope.USER);
        assertThat(fallback.schemas()).containsExactlyInAnyOrderElementsOf(user.schemas());
        assertThat(fallback.tables()).containsExactlyInAnyOrderElementsOf(user.tables());
        assertThat(fallback.functions()).containsExactlyInAnyOrderElementsOf(user.functions());
        assertThat(fallback.procedures()).containsExactlyInAnyOrderElementsOf(user.procedures());
        assertThat(fallback.tablePrivileges()).containsExactlyInAnyOrderElementsOf(user.tablePrivileges());
        assertThat(fallback.columnPrivileges()).containsExactlyInAnyOrderElementsOf(user.columnPrivileges());
        assertThat(fallback.objectPrivileges()).containsExactlyInAnyOrderElementsOf(user.objectPrivileges());
        assertThat(fallback.roleMemberships()).containsExactlyInAnyOrderElementsOf(user.roleMemberships());
        assertThat(fallback.principals()).containsExactlyInAnyOrderElementsOf(user.principals());
    }

    @Test
    void aStrictSnapshotOfAPlainUserFailsAndNamesTheRight() throws SQLException {
        MetadataProvider provider = provider(MetadataScope.DATABASE);
        try (Connection clerk = clerk()) {
            if (everyReaderMayReadTheDatabase()) {
                assertThat(new DatabaseServiceImpl().createMetaInfo(clerk, provider, true).structureInfo().scope())
                        .isEqualTo(MetadataScope.DATABASE);
                return;
            }
            assertThatThrownBy(() -> new DatabaseServiceImpl().createMetaInfo(clerk, provider, true))
                    .isInstanceOfSatisfying(MetadataScopeException.class, e -> {
                        assertThat(e.requested()).isEqualTo(MetadataScope.DATABASE);
                        assertThat(e.available()).isEqualTo(MetadataScope.USER);
                        assertThat(e.requirement()).isEqualTo(provider.scopeRequirement()).isNotEqualTo("none");
                        assertThat(e.getMessage()).contains(provider.scopeRequirement());
                    });
        }
    }

    @Test
    void aSchemaGrantedToTheUserComesWithItsTables() throws Exception {
        run(grantTheHiddenTable());
        try (Connection clerk = clerk()) {
            StructureInfo granted = snapshot(clerk, MetadataScope.USER);

            assertThat(schemas(granted)).contains("hidden");
            assertThat(tables(granted)).contains("hidden.t");
        } finally {
            run(revokeTheHiddenTable());
        }
    }

    @Test
    void userScopeReadsNoCatalogOfTheAdministrator() {
        assumeFalse(catalogOfTheAdministrator().isEmpty(), "both scopes read the same catalog");

        assertThat(userStatements).isNotEmpty();
        for (String forbidden : catalogOfTheAdministrator()) {
            assertThat(userStatements).noneMatch(sql -> sql.toUpperCase(Locale.ROOT).contains(forbidden));
        }
    }

    protected StructureInfo snapshot(Connection connection, MetadataScope scope) throws SQLException {
        return new DatabaseServiceImpl().createMetaInfo(connection, provider(scope)).structureInfo();
    }

    /** Runs {@code statements} as the administrator. */
    protected void run(List<String> statements) throws SQLException {
        try (Connection admin = admin(); Statement statement = admin.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    /** The tables of the snapshot in the schemas of the objects, as {@code schema.table}. */
    protected static Set<String> tables(StructureInfo structure) {
        Set<String> names = new TreeSet<>();
        for (var definition : structure.tables()) {
            TableReference table = definition.table();
            String type = table.type();
            if (inSchemas(table.schema()) && (type == null || "TABLE".equalsIgnoreCase(type)
                    || "BASE TABLE".equalsIgnoreCase(type))) {
                names.add(qualified(table.schema(), table.name()));
            }
        }
        return names;
    }

    /**
     * The schemas of the snapshot; for a database that keeps none, its catalogs, which it names as
     * the schemas.
     */
    protected static Set<String> schemas(StructureInfo structure) {
        Set<String> names = new TreeSet<>();
        structure.schemas().forEach(schema -> names.add(lower(schema.name())));
        if (names.isEmpty()) {
            structure.catalogs().stream().map(CatalogReference::name).forEach(name -> names.add(lower(name)));
        }
        return names;
    }

    /** The functions and procedures of the snapshot in the schemas of the objects. */
    protected static Set<String> routines(StructureInfo structure) {
        Set<String> names = new TreeSet<>();
        structure.functions().stream().filter(f -> inSchemas(f.reference().schema()))
                .forEach(f -> names.add(qualified(f.reference().schema(), f.reference().name())));
        structure.procedures().stream().filter(p -> inSchemas(p.reference().schema()))
                .forEach(p -> names.add(qualified(p.reference().schema(), p.reference().name())));
        return names;
    }

    /** The names of the users and roles. */
    protected static Set<String> principals(StructureInfo structure) {
        Set<String> names = new TreeSet<>();
        structure.principals().forEach(principal -> names.add(lower(principal.name())));
        return names;
    }

    /** The memberships, as {@code grantee > role}. */
    protected static Set<String> memberships(StructureInfo structure) {
        Set<String> names = new TreeSet<>();
        structure.roleMemberships().forEach(m -> names.add(lower(m.grantee()) + " > " + lower(m.role())));
        return names;
    }

    /** The grants on tables in the schemas of the objects, as {@code grantee privilege schema.table}. */
    protected static Set<String> tableGrants(StructureInfo structure) {
        Set<String> grants = new TreeSet<>();
        structure.tablePrivileges().stream().filter(p -> inSchemas(p.table().schema()))
                .forEach(p -> grants.add(lower(p.grantee()) + " " + lower(p.privilege()) + " "
                        + qualified(p.table().schema(), p.table().name())));
        return grants;
    }

    /**
     * The grants on columns in the schemas of the objects, as
     * {@code grantee privilege schema.table.column}.
     */
    protected static Set<String> columnGrants(StructureInfo structure) {
        Set<String> grants = new TreeSet<>();
        for (var p : structure.columnPrivileges()) {
            Optional<TableReference> table = p.column().table();
            if (table.isPresent() && inSchemas(table.get().schema())) {
                grants.add(lower(p.grantee()) + " " + lower(p.privilege()) + " "
                        + qualified(table.get().schema(), table.get().name()) + "." + lower(p.column().name()));
            }
        }
        return grants;
    }

    /**
     * The grants on other objects in the schemas of the objects, routines among them, as
     * {@code grantee privilege schema.object}.
     */
    protected static Set<String> routineGrants(StructureInfo structure) {
        Set<String> grants = new TreeSet<>();
        structure.objectPrivileges().stream()
                .filter(p -> p.schemaName().map(s -> SCHEMAS.contains(lower(s))).orElse(false))
                .forEach(p -> grants.add(lower(p.grantee()) + " " + lower(p.privilege()) + " "
                        + lower(p.schemaName().orElseThrow()) + "." + lower(p.objectName())));
        return grants;
    }

    private static boolean inSchemas(Optional<SchemaReference> schema) {
        return schema.map(s -> SCHEMAS.contains(lower(s.name()))).orElse(false);
    }

    private static String qualified(Optional<SchemaReference> schema, String name) {
        return schema.map(s -> lower(s.name()) + ".").orElse("") + lower(name);
    }

    private static String lower(String name) {
        return name == null ? "" : name.toLowerCase(Locale.ROOT);
    }

    /** A connection that writes down every statement it is given. */
    private static final class Recorder implements InvocationHandler {

        private final Connection target;
        private final List<String> statements = Collections.synchronizedList(new ArrayList<>());

        Recorder(Connection target) {
            this.target = target;
        }

        Connection connection() {
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[] { Connection.class }, this);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (args != null && args.length > 0 && args[0] instanceof String sql
                    && (method.getName().startsWith("prepare") || method.getName().equals("nativeSQL"))) {
                statements.add(sql);
            }
            Object result = call(target, method, args);
            if (result instanceof Statement statement && method.getName().equals("createStatement")) {
                return Proxy.newProxyInstance(Statement.class.getClassLoader(), new Class<?>[] { Statement.class },
                        (p, m, a) -> {
                            if (a != null && a.length > 0 && a[0] instanceof String sql) {
                                statements.add(sql);
                            }
                            return call(statement, m, a);
                        });
            }
            return result;
        }

        private static Object call(Object target, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }
}

/*
* Copyright (c) 2026 Contributors to the Eclipse Foundation.
*
* This program and the accompanying materials are made
* available under the terms of the Eclipse Public License 2.0
* which is available at https://www.eclipse.org/legal/epl-2.0/
*
* SPDX-License-Identifier: EPL-2.0
*/
package org.eclipse.daanse.sql.dialect.db.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Logger;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.jdbc.api.MetadataProvider;
import org.eclipse.daanse.sql.jdbc.api.MetadataScope;
import org.eclipse.daanse.sql.jdbc.api.MetadataScopeException;
import org.eclipse.daanse.sql.jdbc.api.SchemaFilter;
import org.eclipse.daanse.sql.jdbc.api.meta.MetaInfo;
import org.eclipse.daanse.sql.jdbc.api.meta.StructureInfo;
import org.eclipse.daanse.sql.jdbc.impl.DatabaseServiceImpl;
import org.eclipse.daanse.sql.model.schema.CatalogReference;
import org.eclipse.daanse.sql.model.schema.ColumnReference;
import org.eclipse.daanse.sql.model.schema.Named;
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
public abstract class MetadataScopeContract {

    /** The schemas of the objects. */
    private static final Set<String> SCHEMAS = Set.of("shop", "stock", "hidden");

    private StructureInfo database;
    private StructureInfo user;
    private StructureInfo fallback;
    private List<String> userStatements;

    /** For a subclass. */
    protected MetadataScopeContract() {
    }

    /**
     * Starts the database, before anything else.
     *
     * @throws Exception when it does not start
     */
    protected abstract void start() throws Exception;

    /**
     * Stops what {@link #start()} started, after everything else.
     *
     * @throws Exception when that fails
     */
    protected void stop() throws Exception {
    }

    /**
     * {@return a new connection of the administrator, who creates the objects and reads everything}
     *
     * @throws SQLException when it does not open
     */
    protected abstract Connection admin() throws SQLException;

    /**
     * {@return a new connection of {@code clerk}}
     *
     * @throws SQLException when it does not open
     */
    protected abstract Connection clerk() throws SQLException;

    /** {@return the statements that create the objects, run by the administrator} */
    protected abstract List<String> fixture();

    /** {@return the statements that grant {@code clerk} reading {@code hidden.t}, run by the administrator} */
    protected abstract List<String> grantTheHiddenTable();

    /** {@return the statements that take back what {@link #grantTheHiddenTable()} granted} */
    protected abstract List<String> revokeTheHiddenTable();

    /**
     * {@return the provider under test}
     *
     * @param scope the scope it reads in
     */
    protected abstract MetadataProvider provider(MetadataScope scope);

    /** {@return whether every user may read the whole catalog, so that no reader falls back} */
    protected boolean everyReaderMayReadTheDatabase() {
        return false;
    }

    /** {@return whether every user is a schema, so that {@code clerk} sees the name of the hidden schema} */
    protected boolean everyUserIsASchema() {
        return false;
    }

    /**
     * What a statement read in {@link MetadataScope#USER} must not name: the views or tables only an
     * administrator may read. Empty where both scopes read the same catalog views.
     *
     * @return the names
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

    /**
     * Read with a filter that leaves out {@code hidden}, the administrator's snapshot holds nothing of
     * it, and no call names it; it holds all of the other schemas a snapshot of everything holds. The
     * users, roles and memberships belong to no schema and are read as before.
     */
    @Test
    void aSchemaLeftOutIsNotRead() throws SQLException {
        SchemaCalls calls = new SchemaCalls();
        MetaInfo whole;
        MetaInfo some;
        try (Connection admin = admin()) {
            whole = metaInfo(admin, MetadataScope.DATABASE, false);
            some = new DatabaseServiceImpl().createMetaInfo(calls.connection(admin),
                    calls.provider(provider(MetadataScope.DATABASE)), false,
                    SchemaFilter.byName(name -> !"hidden".equalsIgnoreCase(name)));
        }

        assertThat(inventory(whole, "hidden")).isNotEmpty();
        assertThat(inventory(some, "hidden")).isEmpty();
        assertThat(schemas(some.structureInfo())).doesNotContain("hidden");
        for (String schema : List.of("shop", "stock")) {
            assertThat(inventory(some, schema)).as(schema).isEqualTo(inventory(whole, schema));
        }
        assertThat(some.structureInfo().principals())
                .containsExactlyInAnyOrderElementsOf(whole.structureInfo().principals());
        assertThat(some.structureInfo().roleMemberships())
                .containsExactlyInAnyOrderElementsOf(whole.structureInfo().roleMemberships());
        assertThat(calls.calls()).isNotEmpty().noneMatch(SchemaCalls.Call::unbound)
                .noneMatch(call -> "hidden".equalsIgnoreCase(call.schema())
                        || "hidden".equalsIgnoreCase(call.catalog()));
    }

    /**
     * Read without the schemas the database keeps for itself, the snapshot holds the objects' schemas
     * as a snapshot of everything does, and no call names a schema of the database.
     */
    @Test
    void theSchemasOfTheDatabaseAreNotRead() throws SQLException {
        SchemaCalls calls = new SchemaCalls();
        MetaInfo whole;
        MetaInfo own;
        try (Connection admin = admin()) {
            whole = metaInfo(admin, MetadataScope.DATABASE, false);
            own = new DatabaseServiceImpl().createMetaInfo(calls.connection(admin),
                    calls.provider(provider(MetadataScope.DATABASE)), false, (name, system) -> !system);
        }
        Set<String> system = whole.structureInfo().systemSchemas();

        assertThat(system).isNotEmpty().noneMatch(name -> SCHEMAS.contains(lower(name)));
        assertThat(own.structureInfo().systemSchemas()).isEmpty();
        assertThat(own.structureInfo().tables()).noneMatch(t -> t.table().schema()
                .map(schema -> system.contains(schema.name())).orElse(false));
        for (String schema : SCHEMAS) {
            assertThat(inventory(own, schema)).as(schema).isEqualTo(inventory(whole, schema));
        }
        assertThat(calls.calls()).isNotEmpty().noneMatch(call -> call.schema() != null && system.contains(call.schema())
                || call.catalog() != null && system.contains(call.catalog()));
    }

    /**
     * Read on three connections at once, a snapshot is the one read on one: the administrator's in
     * both scopes, and {@code clerk}'s, whose further connections are {@code clerk}'s too. Both read
     * the schemas that are not the database's own, which the database changes by itself, as Oracle
     * counts up a sequence of its event log.
     */
    @Test
    void aSnapshotReadOnSeveralConnectionsIsTheOneReadOnOne() throws SQLException {
        SchemaFilter own = (name, system) -> !system;
        for (MetadataScope scope : MetadataScope.values()) {
            Opened admins = new Opened(this::admin);
            try (Connection admin = admin()) {
                MetaInfo one = new DatabaseServiceImpl().createMetaInfo(admin, provider(scope), false, own);
                MetaInfo several = new DatabaseServiceImpl().createMetaInfo(admin, provider(scope), false, own,
                        admins, 3);

                assertSame("administrator in scope " + scope, several, one);
            }
            assertThat(admins.count).as("further connections").isBetween(1, 2);
        }
        Opened clerks = new Opened(this::clerk);
        try (Connection clerk = clerk()) {
            MetaInfo one = new DatabaseServiceImpl().createMetaInfo(clerk, provider(MetadataScope.USER), false, own);
            MetaInfo several = new DatabaseServiceImpl().createMetaInfo(clerk, provider(MetadataScope.USER), false,
                    own, clerks, 3);

            assertSame("clerk", several, one);
        }
        assertThat(clerks.count).as("further connections").isBetween(1, 2);
    }

    /** {@code actual} is {@code expected}, field by field; a difference is named by its path alone. */
    private static void assertSame(String as, MetaInfo actual, MetaInfo expected) {
        assertThat(inventory(expected, "shop")).as(as).isNotEmpty();
        assertThat(actual).as(as).usingRecursiveComparison().isEqualTo(expected);
    }

    /** Opens a connection. */
    @FunctionalInterface
    private interface Opener {
        Connection open() throws SQLException;
    }

    /** The connections of {@code opener} as a source, counted. */
    private static final class Opened implements DataSource {

        private final Opener opener;
        private int count;

        Opened(Opener opener) {
            this.opener = opener;
        }

        @Override
        public synchronized Connection getConnection() throws SQLException {
            count++;
            return opener.open();
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            throw new SQLFeatureNotSupportedException();
        }

        @Override
        public PrintWriter getLogWriter() {
            return null;
        }

        @Override
        public void setLogWriter(PrintWriter out) {
        }

        @Override
        public void setLoginTimeout(int seconds) {
        }

        @Override
        public int getLoginTimeout() {
            return 0;
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException();
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            throw new SQLException("not a wrapper");
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) {
            return false;
        }
    }

    /**
     * {@return the snapshot of {@code connection}, asked for in {@code scope}}
     *
     * @param connection the reader
     * @param scope      the scope asked for
     * @throws SQLException when the read fails
     */
    protected StructureInfo snapshot(Connection connection, MetadataScope scope) throws SQLException {
        return new DatabaseServiceImpl().createMetaInfo(connection, provider(scope)).structureInfo();
    }

    /**
     * {@return the snapshot of {@code connection} with its indexes, asked for in {@code scope},
     * strictly or not}
     *
     * @param connection the reader
     * @param scope      the scope asked for
     * @param strict     whether a reader that may not read {@code scope} fails
     * @throws SQLException when the read fails
     */
    protected MetaInfo metaInfo(Connection connection, MetadataScope scope, boolean strict) throws SQLException {
        return new DatabaseServiceImpl().createMetaInfo(connection, provider(scope), strict);
    }

    /**
     * Asserts that {@code actual} holds what {@code expected} holds, all of it: the catalogs, schemas,
     * tables, columns, keys, constraints, indexes, views with their queries, triggers, sequences,
     * partitions, functions and procedures with their parameters and bodies, the principals, the
     * memberships and every grant.
     *
     * @param expected the snapshot to hold
     * @param actual   the snapshot that holds it
     */
    protected static void assertSameMetadata(MetaInfo expected, MetaInfo actual) {
        StructureInfo e = expected.structureInfo();
        StructureInfo a = actual.structureInfo();
        assertThat(a.catalogs()).as("catalogs").containsExactlyInAnyOrderElementsOf(e.catalogs());
        assertThat(a.schemas()).as("schemas").containsExactlyInAnyOrderElementsOf(e.schemas());
        assertThat(a.tables()).as("tables").containsExactlyInAnyOrderElementsOf(e.tables());
        assertThat(a.columns()).as("columns").containsExactlyInAnyOrderElementsOf(e.columns());
        assertThat(a.primaryKeys()).as("primary keys").containsExactlyInAnyOrderElementsOf(e.primaryKeys());
        assertThat(a.importedKeys()).as("foreign keys").containsExactlyInAnyOrderElementsOf(e.importedKeys());
        assertThat(a.uniqueConstraints()).as("unique constraints")
                .containsExactlyInAnyOrderElementsOf(e.uniqueConstraints());
        assertThat(a.checkConstraints()).as("checks").containsExactlyInAnyOrderElementsOf(e.checkConstraints());
        assertThat(actual.indexInfos()).as("indexes").containsExactlyInAnyOrderElementsOf(expected.indexInfos());
        assertThat(a.viewDefinitions()).as("views").containsExactlyInAnyOrderElementsOf(e.viewDefinitions());
        assertThat(a.triggers()).as("triggers").containsExactlyInAnyOrderElementsOf(e.triggers());
        assertThat(a.sequences()).as("sequences").containsExactlyInAnyOrderElementsOf(e.sequences());
        assertThat(a.partitions()).as("partitions").containsExactlyInAnyOrderElementsOf(e.partitions());
        assertThat(a.functions()).as("functions").containsExactlyInAnyOrderElementsOf(e.functions());
        assertThat(a.procedures()).as("procedures").containsExactlyInAnyOrderElementsOf(e.procedures());
        assertThat(a.principals()).as("principals").containsExactlyInAnyOrderElementsOf(e.principals());
        assertThat(a.roleMemberships()).as("memberships").containsExactlyInAnyOrderElementsOf(e.roleMemberships());
        assertThat(a.tablePrivileges()).as("grants on tables")
                .containsExactlyInAnyOrderElementsOf(e.tablePrivileges());
        assertThat(a.columnPrivileges()).as("grants on columns")
                .containsExactlyInAnyOrderElementsOf(e.columnPrivileges());
        assertThat(a.objectPrivileges()).as("grants on routines")
                .containsExactlyInAnyOrderElementsOf(e.objectPrivileges());
    }

    /**
     * What a snapshot holds in {@code schema}, one line for each object, as
     * {@code kind table.name detail}: the tables and views with their columns, the keys, constraints
     * and indexes, the query of each view, the triggers, functions and procedures with their
     * parameters, each body as {@code body} where the snapshot holds it, the sequences and the grants.
     * Names in lower case.
     *
     * @param info   the snapshot
     * @param schema the schema
     * @return the lines, sorted
     */
    protected static Set<String> inventory(MetaInfo info, String schema) {
        StructureInfo s = info.structureInfo();
        Set<String> lines = new TreeSet<>();
        for (var table : s.tables()) {
            if (isIn(table.table().schema(), schema)) {
                lines.add(lower(table.table().type()) + " " + lower(table.table().name()));
            }
        }
        for (var column : s.columns()) {
            TableReference table = column.column().table().orElseThrow();
            if (isIn(table.schema(), schema)) {
                lines.add("column " + lower(table.name()) + "." + lower(column.column().name()));
            }
        }
        s.primaryKeys().stream().filter(pk -> isIn(pk.table().schema(), schema))
                .forEach(pk -> lines.add("primary key " + lower(pk.table().name()) + " " + names(pk.columns())));
        s.uniqueConstraints().stream().filter(uc -> isIn(uc.table().schema(), schema))
                .forEach(uc -> lines.add("unique " + lower(uc.table().name()) + "." + lower(uc.name()) + " "
                        + names(uc.columns())));
        s.checkConstraints().stream().filter(cc -> isIn(cc.table().schema(), schema))
                .forEach(cc -> lines.add("check " + lower(cc.table().name()) + "." + lower(cc.name())));
        for (var key : s.importedKeys()) {
            TableReference table = key.foreignKeyColumn().table().orElseThrow();
            if (isIn(table.schema(), schema)) {
                lines.add("foreign key " + lower(table.name()) + "." + lower(key.foreignKeyColumn().name()) + " -> "
                        + lower(key.primaryKeyColumn().table().orElseThrow().name()) + "."
                        + lower(key.primaryKeyColumn().name()));
            }
        }
        for (var index : info.indexInfos()) {
            if (isIn(index.tableReference().schema(), schema)) {
                index.indexInfoItems().forEach(item -> lines.add("index " + lower(index.tableReference().name()) + "."
                        + lower(item.indexName().orElse("")) + " "
                        + lower(item.column().map(ColumnReference::name).orElse(""))));
            }
        }
        s.viewDefinitions().stream().filter(v -> isIn(v.view().schema(), schema))
                .forEach(v -> lines.add("query of " + lower(v.view().name()) + body(v.viewBody())));
        s.triggers().stream().filter(t -> isIn(t.reference().table().schema(), schema))
                .forEach(t -> lines.add("trigger " + lower(t.reference().table().name()) + "."
                        + lower(t.reference().name()) + body(t.body())));
        s.functions().stream().filter(f -> isIn(f.reference().schema(), schema))
                .forEach(f -> lines.add("function " + lower(f.reference().name()) + " " + names(f.columns())
                        + body(f.body())));
        s.procedures().stream().filter(p -> isIn(p.reference().schema(), schema))
                .forEach(p -> lines.add("procedure " + lower(p.reference().name()) + " " + names(p.columns())
                        + body(p.body())));
        s.sequences().stream().filter(q -> isIn(q.reference().schema(), schema))
                .forEach(q -> lines.add("sequence " + lower(q.reference().name())));
        s.tablePrivileges().stream().filter(p -> isIn(p.table().schema(), schema))
                .forEach(p -> lines.add("grant " + lower(p.privilege()) + " on " + lower(p.table().name()) + " to "
                        + lower(p.grantee())));
        for (var p : s.columnPrivileges()) {
            TableReference table = p.column().table().orElseThrow();
            if (isIn(table.schema(), schema)) {
                lines.add("grant " + lower(p.privilege()) + " on " + lower(table.name()) + "."
                        + lower(p.column().name()) + " to " + lower(p.grantee()));
            }
        }
        s.objectPrivileges().stream().filter(p -> p.schemaName().map(n -> lower(n).equals(schema)).orElse(false))
                .forEach(p -> lines.add("grant " + lower(p.privilege()) + " on " + lower(p.objectName()) + " to "
                        + lower(p.grantee())));
        return lines;
    }

    private static boolean isIn(Optional<SchemaReference> reference, String schema) {
        return reference.map(s -> lower(s.name()).equals(schema)).orElse(false);
    }

    private static String names(List<? extends Named> named) {
        return named.stream().map(n -> lower(n.name())).toList().toString();
    }

    private static String body(Optional<String> body) {
        return body.filter(b -> !b.isBlank()).isPresent() ? " body" : "";
    }

    /**
     * Runs {@code statements} as the administrator.
     *
     * @param statements the statements, in order
     * @throws SQLException when one fails
     */
    protected void run(List<String> statements) throws SQLException {
        try (Connection admin = admin(); Statement statement = admin.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    /**
     * {@return the tables of the snapshot in the schemas of the objects, as {@code schema.table}}
     *
     * @param structure the snapshot
     */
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
     * {@return the schemas of the snapshot; for a database that keeps none, its catalogs, which it
     * names as the schemas}
     *
     * @param structure the snapshot
     */
    protected static Set<String> schemas(StructureInfo structure) {
        Set<String> names = new TreeSet<>();
        structure.schemas().forEach(schema -> names.add(lower(schema.name())));
        if (names.isEmpty()) {
            structure.catalogs().stream().map(CatalogReference::name).forEach(name -> names.add(lower(name)));
        }
        return names;
    }

    /**
     * {@return the functions and procedures of the snapshot in the schemas of the objects}
     *
     * @param structure the snapshot
     */
    protected static Set<String> routines(StructureInfo structure) {
        Set<String> names = new TreeSet<>();
        structure.functions().stream().filter(f -> inSchemas(f.reference().schema()))
                .forEach(f -> names.add(qualified(f.reference().schema(), f.reference().name())));
        structure.procedures().stream().filter(p -> inSchemas(p.reference().schema()))
                .forEach(p -> names.add(qualified(p.reference().schema(), p.reference().name())));
        return names;
    }

    /**
     * {@return the names of the users and roles}
     *
     * @param structure the snapshot
     */
    protected static Set<String> principals(StructureInfo structure) {
        Set<String> names = new TreeSet<>();
        structure.principals().forEach(principal -> names.add(lower(principal.name())));
        return names;
    }

    /**
     * {@return the memberships, as {@code grantee > role}}
     *
     * @param structure the snapshot
     */
    protected static Set<String> memberships(StructureInfo structure) {
        Set<String> names = new TreeSet<>();
        structure.roleMemberships().forEach(m -> names.add(lower(m.grantee()) + " > " + lower(m.role())));
        return names;
    }

    /**
     * {@return the grants on tables in the schemas of the objects, as
     * {@code grantee privilege schema.table}}
     *
     * @param structure the snapshot
     */
    protected static Set<String> tableGrants(StructureInfo structure) {
        Set<String> grants = new TreeSet<>();
        structure.tablePrivileges().stream().filter(p -> inSchemas(p.table().schema()))
                .forEach(p -> grants.add(lower(p.grantee()) + " " + lower(p.privilege()) + " "
                        + qualified(p.table().schema(), p.table().name())));
        return grants;
    }

    /**
     * {@return the grants on columns in the schemas of the objects, as
     * {@code grantee privilege schema.table.column}}
     *
     * @param structure the snapshot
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
     * {@return the grants on other objects in the schemas of the objects, routines among them, as
     * {@code grantee privilege schema.object}}
     *
     * @param structure the snapshot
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

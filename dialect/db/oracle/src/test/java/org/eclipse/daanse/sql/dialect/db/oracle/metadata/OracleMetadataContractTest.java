/*
* Copyright (c) 2026 Contributors to the Eclipse Foundation.
*
* This program and the accompanying materials are made
* available under the terms of the Eclipse Public License 2.0
* which is available at https://www.eclipse.org/legal/epl-2.0/
*
* SPDX-License-Identifier: EPL-2.0
*/
package org.eclipse.daanse.sql.dialect.db.oracle.metadata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.eclipse.daanse.sql.dialect.db.testsupport.MetadataProviderContract;
import org.eclipse.daanse.sql.jdbc.api.MetadataProvider;
import org.eclipse.daanse.sql.jdbc.api.MetadataScope;
import org.eclipse.daanse.sql.jdbc.api.schema.ColumnPrivilege;
import org.eclipse.daanse.sql.jdbc.api.schema.DatabasePrincipal;
import org.eclipse.daanse.sql.jdbc.api.schema.RoleMembership;
import org.eclipse.daanse.sql.jdbc.api.schema.TablePrivilege;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.model.schema.Trigger;
import org.eclipse.daanse.sql.model.schema.Trigger.TriggerEvent;
import org.eclipse.daanse.sql.model.schema.Trigger.TriggerTiming;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.testcontainers.oracle.OracleContainer;

/**
 * The metadata contract on Oracle, in a container. A schema is a user: the orders lie in the
 * container's user, the products in the user STOCK. SYSTEM creates the objects, as only it may create
 * them in both; the container's user reads them, in {@link MetadataScope#DATABASE} with the right to
 * read the dictionary ({@code SELECT_CATALOG_ROLE}).
 */
@EnabledIfSystemProperty(named = "integration.docker", matches = "true")
class OracleMetadataContractTest extends MetadataProviderContract {

    @SuppressWarnings("resource")
    private final OracleContainer container = new OracleContainer("gvenzl/oracle-free:23-slim-faststart")
            .withStartupTimeout(Duration.ofMinutes(5));

    private Connection system;

    @Override
    protected Connection open() throws Exception {
        container.start();
        system = DriverManager.getConnection(container.getJdbcUrl(), "system", container.getPassword());
        try (var s = system.createStatement()) {
            s.execute("CREATE USER STOCK IDENTIFIED BY stock QUOTA UNLIMITED ON USERS");
            s.execute("GRANT SELECT_CATALOG_ROLE TO " + container.getUsername());
        }
        return DriverManager.getConnection(container.getJdbcUrl(), container.getUsername(), container.getPassword());
    }

    @Override
    protected Connection fixtureConnection() {
        return system;
    }

    /** SYSTEM creates it; its owner needs the rights to own one. */
    @Override
    protected List<String> createMaterializedView() {
        return List.of("GRANT CREATE MATERIALIZED VIEW, CREATE TABLE TO " + sales(),
                "CREATE MATERIALIZED VIEW " + sales() + ".mv_orders AS SELECT id, qty FROM " + sales() + ".orders");
    }

    @Override
    protected List<String> createDeferrableForeignKey() {
        return List.of("CREATE TABLE " + sales() + ".late_line (id INT NOT NULL, orders_id INT,"
                + " CONSTRAINT pk_late_line PRIMARY KEY (id), CONSTRAINT fk_late_line_orders FOREIGN KEY (orders_id)"
                + " REFERENCES " + sales() + ".orders (id) DEFERRABLE INITIALLY DEFERRED)");
    }

    @Override
    protected MetadataProvider provider() {
        return new OracleMetadataProvider();
    }

    @Override
    protected void close() throws Exception {
        if (system != null) {
            system.close();
        }
        container.stop();
    }

    @Override
    protected String sales() {
        return container.getUsername().toUpperCase(Locale.ROOT);
    }

    @Override
    protected String stock() {
        return "STOCK";
    }

    /** A text column counts characters, not bytes, as the DDL of the Oracle dialect declares it. */
    @Override
    protected String text(int length) {
        return "VARCHAR2(" + length + " CHAR)";
    }

    @Override
    protected List<String> createSchema(String name) {
        return List.of();
    }

    /** SYSTEM creates the index; without the schema it would be SYSTEM's. */
    @Override
    protected String indexName(String schema, String name) {
        return schema + "." + name;
    }

    /** Oracle has no {@code COMMENT ON VIEW}; a view takes {@code COMMENT ON TABLE}. */
    @Override
    protected List<String> comments() {
        return List.of("COMMENT ON TABLE STOCK.product IS '" + PRODUCT_COMMENT + "'",
                "COMMENT ON COLUMN STOCK.product.code IS '" + CODE_COMMENT + "'",
                "COMMENT ON TABLE " + sales() + ".v_orders IS '" + VIEW_COMMENT + "'",
                "COMMENT ON COLUMN " + sales() + ".v_orders.qty IS '" + VIEW_COLUMN_COMMENT + "'");
    }

    @Override
    protected List<String> afterStock() {
        return List.of("GRANT REFERENCES ON STOCK.product TO " + sales(), "GRANT SELECT ON STOCK.defaults TO " + sales());
    }

    @Test
    void theSequencesOfOracleItselfAreRead() throws SQLException {
        assertThat(provider().getAllSequences(connection(), null, "SYS")).isNotEmpty();
    }

    /**
     * The container's user reads in {@link MetadataScope#USER}, from views every user may read: every
     * user, the roles it holds, also one it holds through another role, and the memberships among
     * them; a role it does not hold stays unseen. It reads in a session of its own, which has the
     * roles granted before it began.
     */
    @Test
    void usersRolesAndMembershipsAreReadWithPlainReadRights() throws SQLException {
        try (var s = system.createStatement()) {
            s.execute("CREATE ROLE R_PARENT");
            s.execute("CREATE ROLE R_CHILD");
            s.execute("CREATE ROLE R_OTHER");
            s.execute("GRANT R_PARENT TO R_CHILD WITH ADMIN OPTION");
            s.execute("GRANT R_CHILD TO " + sales());
        }
        try (Connection reader = DriverManager.getConnection(container.getJdbcUrl(), container.getUsername(),
                container.getPassword())) {
            MetadataProvider user = provider().withScope(MetadataScope.USER);
            List<DatabasePrincipal> principals = user.getAllPrincipals(reader).orElseThrow();
            assertThat(principals).as("the users and roles")
                    .extracting(DatabasePrincipal::name, DatabasePrincipal::kind)
                    .contains(tuple(sales(), DatabasePrincipal.KIND_USER), tuple("STOCK", DatabasePrincipal.KIND_USER),
                            tuple("SYSTEM", DatabasePrincipal.KIND_USER), tuple("R_CHILD", DatabasePrincipal.KIND_ROLE),
                            tuple("R_PARENT", DatabasePrincipal.KIND_ROLE))
                    .doesNotContain(tuple("R_OTHER", DatabasePrincipal.KIND_ROLE));

            List<RoleMembership> memberships = user.getAllRoleMemberships(reader).orElseThrow();
            assertThat(memberships).as("the memberships")
                    .extracting(RoleMembership::grantee, RoleMembership::role, m -> m.adminOption().orElse(null))
                    .contains(tuple(sales(), "R_CHILD", "NO"), tuple("R_CHILD", "R_PARENT", "YES"));
        }
    }

    /**
     * A grant on some columns of a table is read for its owner, in {@link MetadataScope#USER} from
     * {@code ALL_COL_PRIVS}, which names the owner {@code TABLE_SCHEMA}, in
     * {@link MetadataScope#DATABASE} from {@code DBA_COL_PRIVS}, which names it {@code OWNER}.
     */
    @Test
    void columnPrivilegesAreReadByTheOwner() throws SQLException {
        try (var s = system.createStatement()) {
            s.execute("GRANT UPDATE (qty) ON " + sales() + ".orders TO STOCK");
        }
        for (MetadataScope scope : MetadataScope.values()) {
            List<ColumnPrivilege> privileges = provider().withScope(scope)
                    .getColumnPrivileges(connection(), null, sales(), "ORDERS", null).orElseThrow();

            assertThat(privileges).as("in scope %s", scope)
                    .extracting(p -> p.column().name(), ColumnPrivilege::grantee, ColumnPrivilege::privilege)
                    .contains(tuple("QTY", "STOCK", "UPDATE"));
        }
    }

    /**
     * A reader that may read the DBA_ views ({@code SELECT_CATALOG_ROLE}) and nothing else reads in
     * {@link MetadataScope#DATABASE} every role, every membership and every grant, also those that
     * concern neither it nor an object of its own: a role it does not hold, the membership of another
     * user in it, the grants on the tables of another schema, on the whole table and on a column. In
     * {@link MetadataScope#USER}, the container's user sees none of these.
     */
    @Test
    void aReaderOfTheDictionarySeesEveryRoleMembershipAndGrant() throws SQLException {
        try (var s = system.createStatement()) {
            s.execute("CREATE USER AUDITOR IDENTIFIED BY auditor");
            s.execute("GRANT CREATE SESSION, SELECT_CATALOG_ROLE TO AUDITOR");
            s.execute("CREATE ROLE R_AUDITED");
            s.execute("GRANT R_AUDITED TO STOCK");
            s.execute("GRANT SELECT ON " + sales() + ".orders TO R_AUDITED");
            s.execute("GRANT UPDATE (qty) ON " + sales() + ".orders TO R_AUDITED");
        }
        MetadataProvider database = provider();
        try (Connection auditor = DriverManager.getConnection(container.getJdbcUrl(), "AUDITOR", "auditor")) {
            assertThat(database.effectiveScope(auditor)).isEqualTo(MetadataScope.DATABASE);
            assertThat(database.getAllPrincipals(auditor).orElseThrow()).as("a role the auditor does not hold")
                    .extracting(DatabasePrincipal::name, DatabasePrincipal::kind)
                    .contains(tuple("R_AUDITED", DatabasePrincipal.KIND_ROLE));
            assertThat(database.getAllRoleMemberships(auditor).orElseThrow()).as("the membership of another user")
                    .extracting(RoleMembership::grantee, RoleMembership::role).contains(tuple("STOCK", "R_AUDITED"));
            assertThat(database.getAllTablePrivileges(auditor, null, sales(), null).orElseThrow())
                    .as("a grant on a table of another schema")
                    .extracting(p -> p.table().name(), TablePrivilege::grantee, TablePrivilege::privilege)
                    .contains(tuple("ORDERS", "R_AUDITED", "SELECT"));
            assertThat(database.getColumnPrivileges(auditor, null, sales(), "ORDERS", null).orElseThrow())
                    .as("a grant on a column of a table of another schema")
                    .extracting(p -> p.column().name(), ColumnPrivilege::grantee, ColumnPrivilege::privilege)
                    .contains(tuple("QTY", "R_AUDITED", "UPDATE"));
        }
        MetadataProvider user = provider().withScope(MetadataScope.USER);
        try (Connection reader = DriverManager.getConnection(container.getJdbcUrl(), container.getUsername(),
                container.getPassword())) {
            assertThat(user.getAllPrincipals(reader).orElseThrow()).as("plain read rights")
                    .extracting(DatabasePrincipal::name).doesNotContain("R_AUDITED");
            assertThat(user.getAllRoleMemberships(reader).orElseThrow()).as("plain read rights")
                    .extracting(RoleMembership::role).doesNotContain("R_AUDITED");
        }
    }

    /**
     * {@code PUBLIC} is no user, so no schema the provider lists, and none the database keeps for
     * itself: a PUBLIC synonym that points into a schema of a user is read with that schema and is
     * named in {@code PUBLIC}, so that leaving out the schemas of the database keeps it.
     */
    @Test
    void publicIsNoSchema() throws SQLException {
        MetadataProvider provider = provider();

        assertThat(provider.getAllSchemas(connection(), null).orElseThrow())
                .extracting(SchemaReference::name).doesNotContain("PUBLIC").contains(sales().toUpperCase(Locale.ROOT));
        assertThat(provider.getSystemSchemas(connection())).doesNotContain("PUBLIC");
    }

    /**
     * A trigger of the snapshot fires on a table or a view: those on a schema (DDL, LOGOFF) and on the
     * database (STARTUP) are not read, the table and view triggers beside them are, with their events.
     * A trigger {@code TRG_A} owns on a table of {@code TRG_B} is read once, with its table, in
     * {@code TRG_B}.
     */
    @Test
    void theTriggersOnATableOrAViewAreReadInTheSchemaOfTheirTable() throws SQLException {
        try (var s = system.createStatement()) {
            s.execute("CREATE USER TRG_A NO AUTHENTICATION QUOTA UNLIMITED ON USERS");
            s.execute("CREATE USER TRG_B NO AUTHENTICATION QUOTA UNLIMITED ON USERS");
        }
        try (var s = system.createStatement()) {
            // the owner of a trigger on the database needs the right to administer such triggers
            for (String sql : List.of("GRANT ADMINISTER DATABASE TRIGGER TO TRG_A",
                    "CREATE TABLE TRG_A.items (id INT PRIMARY KEY, qty INT)",
                    "CREATE VIEW TRG_A.v_items AS SELECT id, qty FROM TRG_A.items",
                    "CREATE TABLE TRG_B.orders (id INT PRIMARY KEY)",
                    "CREATE TRIGGER TRG_A.trg_items BEFORE INSERT OR UPDATE ON TRG_A.items FOR EACH ROW\n"
                            + "BEGIN NULL; END;",
                    "CREATE TRIGGER TRG_A.trg_v_items INSTEAD OF DELETE ON TRG_A.v_items FOR EACH ROW\n"
                            + "BEGIN NULL; END;",
                    "CREATE TRIGGER TRG_A.trg_orders AFTER DELETE ON TRG_B.orders FOR EACH ROW\nBEGIN NULL; END;",
                    "CREATE TRIGGER TRG_A.trg_created AFTER CREATE ON TRG_A.SCHEMA\nBEGIN NULL; END;",
                    "CREATE TRIGGER TRG_A.trg_logoff BEFORE LOGOFF ON TRG_A.SCHEMA\nBEGIN NULL; END;",
                    "CREATE TRIGGER TRG_A.trg_started AFTER STARTUP ON DATABASE\nBEGIN NULL; END;")) {
                s.execute(sql);
            }
            MetadataProvider provider = provider();
            List<Trigger> ofA = provider.getAllTriggers(connection(), null, "TRG_A");
            List<Trigger> ofB = provider.getAllTriggers(connection(), null, "TRG_B");

            assertThat(ofA).extracting(Trigger::name, t -> t.table().name(), Trigger::timing, Trigger::events)
                    .containsExactlyInAnyOrder(
                            tuple("TRG_ITEMS", "ITEMS", TriggerTiming.BEFORE,
                                    List.of(TriggerEvent.INSERT, TriggerEvent.UPDATE)),
                            tuple("TRG_V_ITEMS", "V_ITEMS", TriggerTiming.INSTEAD_OF, List.of(TriggerEvent.DELETE)));
            assertThat(ofB).extracting(Trigger::name, t -> t.table().name(), Trigger::timing, Trigger::events)
                    .containsExactly(tuple("TRG_ORDERS", "ORDERS", TriggerTiming.AFTER, List.of(TriggerEvent.DELETE)));
            assertThat(ofA).allSatisfy(t -> assertThat(t.table().schema()).map(SchemaReference::name)
                    .contains("TRG_A"));
            assertThat(ofB).allSatisfy(t -> assertThat(t.table().schema()).map(SchemaReference::name)
                    .contains("TRG_B"));
            assertThat(provider.getTriggers(connection(), null, "TRG_B", "ORDERS")).extracting(Trigger::name)
                    .containsExactly("TRG_ORDERS");
            assertThat(provider.getTriggers(connection(), null, "TRG_A", "ITEMS")).extracting(Trigger::name)
                    .containsExactly("TRG_ITEMS");
        } finally {
            try (var s = system.createStatement()) {
                s.execute("DROP USER TRG_A CASCADE");
                s.execute("DROP USER TRG_B CASCADE");
            }
        }
    }

    /**
     * A trigger on a nested table column of a view fires on the rows of the collection, not on the view: the
     * snapshot has no place for it, and both readings leave it out. The trigger on the view itself is read. The
     * warning that names the trigger left out is {@code PassedOver.leftOut}'s, which {@code PassedOverTest} checks;
     * the provider's own logger is out of a test's reach.
     */
    @Test
    void aTriggerOnANestedTableColumnOfAViewIsLeftOut() throws SQLException {
        try (var s = system.createStatement()) {
            s.execute("CREATE USER TRG_N NO AUTHENTICATION QUOTA UNLIMITED ON USERS");
        }
        try (var s = system.createStatement()) {
            for (String sql : List.of("CREATE TYPE TRG_N.phones AS TABLE OF VARCHAR2(20)",
                    "CREATE TABLE TRG_N.people (id NUMBER PRIMARY KEY, nums TRG_N.phones)"
                            + " NESTED TABLE nums STORE AS people_nums",
                    "CREATE VIEW TRG_N.v_people AS SELECT id, nums FROM TRG_N.people",
                    "CREATE TRIGGER TRG_N.trg_nested INSTEAD OF INSERT ON NESTED TABLE nums OF TRG_N.v_people"
                            + " FOR EACH ROW\nBEGIN NULL; END;",
                    "CREATE TRIGGER TRG_N.trg_v_people INSTEAD OF INSERT ON TRG_N.v_people FOR EACH ROW\n"
                            + "BEGIN NULL; END;")) {
                s.execute(sql);
            }
            MetadataProvider provider = provider();

            assertThat(provider.getAllTriggers(connection(), null, "TRG_N"))
                    .extracting(Trigger::name, t -> t.table().name(), Trigger::timing, Trigger::events)
                    .containsExactly(
                            tuple("TRG_V_PEOPLE", "V_PEOPLE", TriggerTiming.INSTEAD_OF, List.of(TriggerEvent.INSERT)));
            assertThat(provider.getTriggers(connection(), null, "TRG_N", "V_PEOPLE")).extracting(Trigger::name)
                    .containsExactly("TRG_V_PEOPLE");
        } finally {
            try (var s = system.createStatement()) {
                s.execute("DROP USER TRG_N CASCADE");
            }
        }
    }

    /** The users Oracle made for itself and its components; their number depends on the release. */
    @Override
    protected Set<String> systemSchemas() {
        return Set.of("SYS", "SYSTEM");
    }

    @Override
    protected boolean systemSchemasAreAll() {
        return false;
    }
}

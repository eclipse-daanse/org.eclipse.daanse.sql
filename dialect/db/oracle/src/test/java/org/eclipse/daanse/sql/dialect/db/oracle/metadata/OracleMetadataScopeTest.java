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
import java.sql.JDBCType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.eclipse.daanse.sql.dialect.db.testsupport.MetadataScopeContract;
import org.eclipse.daanse.sql.jdbc.api.DatabaseService;
import org.eclipse.daanse.sql.jdbc.api.MetadataProvider;
import org.eclipse.daanse.sql.jdbc.api.MetadataScope;
import org.eclipse.daanse.sql.jdbc.api.meta.StructureInfo;
import org.eclipse.daanse.sql.jdbc.api.meta.TypeInfo;
import org.eclipse.daanse.sql.jdbc.impl.DatabaseServiceImpl;
import org.eclipse.daanse.sql.model.schema.ColumnDefinition;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.testcontainers.oracle.OracleContainer;

/**
 * The scopes on Oracle, in a container. A schema is a user: {@code shop}, {@code stock} and
 * {@code hidden} are users that cannot log in. SYSTEM creates the objects and reads in
 * {@link MetadataScope#DATABASE}; {@code auditor}, which may log in and read the dictionary
 * ({@code SELECT_CATALOG_ROLE}) and nothing else, reads the whole database too.
 */
@EnabledIfSystemProperty(named = "integration.docker", matches = "true")
class OracleMetadataScopeTest extends MetadataScopeContract {

    @SuppressWarnings("resource")
    private final OracleContainer container = new OracleContainer("gvenzl/oracle-free:23-slim-faststart")
            .withStartupTimeout(Duration.ofMinutes(5));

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
        return DriverManager.getConnection(container.getJdbcUrl(), "system", container.getPassword());
    }

    @Override
    protected Connection clerk() throws SQLException {
        return DriverManager.getConnection(container.getJdbcUrl(), "clerk", "clerk");
    }

    private Connection auditor() throws SQLException {
        return DriverManager.getConnection(container.getJdbcUrl(), "auditor", "auditor");
    }

    @Override
    protected List<String> fixture() {
        return List.of("CREATE USER shop NO AUTHENTICATION QUOTA UNLIMITED ON USERS",
                "CREATE USER stock NO AUTHENTICATION QUOTA UNLIMITED ON USERS",
                "CREATE USER hidden NO AUTHENTICATION QUOTA UNLIMITED ON USERS",
                "CREATE TABLE shop.orders (id INT PRIMARY KEY, qty INT)",
                "CREATE TABLE stock.product (id INT PRIMARY KEY)",
                "CREATE TABLE stock.secret (id INT PRIMARY KEY)",
                "CREATE TABLE hidden.t (id INT PRIMARY KEY)",
                "CREATE FUNCTION stock.f RETURN NUMBER AS BEGIN RETURN 1; END;",
                "CREATE ROLE r_reader", "CREATE ROLE r_other",
                "GRANT SELECT ON shop.orders TO r_reader", "GRANT SELECT ON stock.product TO r_reader",
                "GRANT SELECT ON stock.secret TO r_other",
                "CREATE USER clerk IDENTIFIED BY clerk", "GRANT CREATE SESSION TO clerk",
                "GRANT r_reader TO clerk", "GRANT UPDATE (qty) ON shop.orders TO clerk",
                "GRANT EXECUTE ON stock.f TO clerk",
                "CREATE USER other IDENTIFIED BY other", "GRANT CREATE SESSION TO other", "GRANT r_other TO other",
                "CREATE USER auditor IDENTIFIED BY auditor", "GRANT CREATE SESSION, SELECT_CATALOG_ROLE TO auditor");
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
        return new OracleMetadataProvider(scope);
    }

    @Override
    protected boolean everyUserIsASchema() {
        return true;
    }

    @Override
    protected List<String> catalogOfTheAdministrator() {
        return List.of("DBA_");
    }

    /**
     * The timestamps with time zone and the intervals, which Oracle's driver reports with codes of its
     * own, which the Oracle provider knows. Read through the driver with them, a timestamp with time
     * zone, local or not, is {@link JDBCType#TIMESTAMP_WITH_TIMEZONE}, an interval, which has no JDBC
     * type, {@link JDBCType#OTHER}; so they are in the type catalog. Without a provider the codes are
     * unknown, and all four are {@link JDBCType#OTHER}. The provider, which reads the columns of a
     * snapshot, reads them from the dictionary by their name and leaves them {@link JDBCType#OTHER}, the
     * name as the dictionary spells it; the Oracle dialect writes such a type back as it is named.
     */
    @Test
    void oraclesOwnTypes() throws SQLException {
        run(List.of("""
                CREATE TABLE stock.moments (tstz TIMESTAMP(6) WITH TIME ZONE, tsltz TIMESTAMP(6) WITH LOCAL TIME ZONE,
                    iym INTERVAL YEAR(2) TO MONTH, ids INTERVAL DAY(2) TO SECOND(6))"""));
        DatabaseService service = new DatabaseServiceImpl();
        MetadataProvider oracle = provider(MetadataScope.DATABASE);
        // The codes of the Oracle provider, which reads nothing itself, so that the service reads
        // through the driver.
        MetadataProvider codes = new MetadataProvider() {
            @Override
            public Optional<JDBCType> jdbcTypeOf(int vendorTypeCode) {
                return oracle.jdbcTypeOf(vendorTypeCode);
            }
        };
        try (Connection admin = admin()) {
            assertThat(service.getColumnDefinitions(admin, MetadataProvider.EMPTY, null, "STOCK", "MOMENTS", null))
                    .as("read through the driver without a provider")
                    .extracting(c -> c.column().name(), c -> c.columnMetaData().dataType())
                    .containsExactly(tuple("TSTZ", JDBCType.OTHER), tuple("TSLTZ", JDBCType.OTHER),
                            tuple("IYM", JDBCType.OTHER), tuple("IDS", JDBCType.OTHER));

            assertThat(service.getColumnDefinitions(admin, codes, null, "STOCK", "MOMENTS", null))
                    .as("read through the driver")
                    .extracting(c -> c.column().name(), c -> c.columnMetaData().dataType(),
                            c -> c.columnMetaData().typeName())
                    .containsExactly(tuple("TSTZ", JDBCType.TIMESTAMP_WITH_TIMEZONE, "TIMESTAMP(6) WITH TIME ZONE"),
                            tuple("TSLTZ", JDBCType.TIMESTAMP_WITH_TIMEZONE, "TIMESTAMP(6) WITH LOCAL TIME ZONE"),
                            tuple("IYM", JDBCType.OTHER, "INTERVAL YEAR(2) TO MONTH"),
                            tuple("IDS", JDBCType.OTHER, "INTERVAL DAY(2) TO SECOND(6)"));

            List<ColumnDefinition> byTheProvider = service.getColumnDefinitions(admin, oracle, null, "STOCK",
                    "MOMENTS", null);
            assertThat(byTheProvider).as("read by the provider")
                    .filteredOn(c -> c.column().table().map(TableReference::name).filter("MOMENTS"::equals).isPresent())
                    .extracting(c -> c.column().name(), c -> c.columnMetaData().dataType(),
                            c -> c.columnMetaData().typeName())
                    .containsExactly(tuple("TSTZ", JDBCType.OTHER, "TIMESTAMP(6) WITH TIME ZONE"),
                            tuple("TSLTZ", JDBCType.OTHER, "TIMESTAMP(6) WITH LOCAL TIME ZONE"),
                            tuple("IYM", JDBCType.OTHER, "INTERVAL YEAR(2) TO MONTH"),
                            tuple("IDS", JDBCType.OTHER, "INTERVAL DAY(2) TO SECOND(6)"));

            assertThat(service.getTypeInfo(admin, codes)).as("the type catalog")
                    .extracting(TypeInfo::typeName, TypeInfo::dataType)
                    .contains(tuple("TIMESTAMP WITH TIME ZONE", JDBCType.TIMESTAMP_WITH_TIMEZONE),
                            tuple("TIMESTAMP WITH LOCAL TIME ZONE", JDBCType.TIMESTAMP_WITH_TIMEZONE),
                            tuple("INTERVALYM", JDBCType.OTHER), tuple("INTERVALDS", JDBCType.OTHER));
        } finally {
            run(List.of("DROP TABLE stock.moments"));
        }
    }

    /**
     * A reader of the dictionary, who has no right on any table, reads the whole database: the
     * {@code ALL_} views show it nothing of the three schemas, the {@code DBA_} views everything.
     */
    @Test
    void databaseScopeForAReaderOfTheDictionary() throws SQLException {
        try (Connection auditor = auditor()) {
            try (Statement statement = auditor.createStatement();
                    ResultSet rs = statement.executeQuery(
                            "SELECT COUNT(*) FROM ALL_TABLES WHERE OWNER IN ('SHOP', 'STOCK', 'HIDDEN')")) {
                rs.next();
                assertThat(rs.getInt(1)).as("the tables ALL_TABLES shows the auditor").isZero();
            }
            StructureInfo structure = snapshot(auditor, MetadataScope.DATABASE);

            assertThat(structure.scope()).isEqualTo(MetadataScope.DATABASE);
            assertThat(tables(structure)).containsExactlyInAnyOrder("shop.orders", "stock.product", "stock.secret",
                    "hidden.t");
            assertThat(memberships(structure)).contains("clerk > r_reader", "other > r_other");
            assertThat(tableGrants(structure)).contains("r_other select stock.secret");
            assertThat(columnGrants(structure)).contains("clerk update shop.orders.qty");
        }
    }
}

/*
* Copyright (c) 2026 Contributors to the Eclipse Foundation.
*
* This program and the accompanying materials are made
* available under the terms of the Eclipse Public License 2.0
* which is available at https://www.eclipse.org/legal/epl-2.0/
*
* SPDX-License-Identifier: EPL-2.0
*/
package org.eclipse.daanse.sql.dialect.db.h2.metadata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.eclipse.daanse.sql.jdbc.api.MetadataProvider;
import org.eclipse.daanse.sql.jdbc.api.MetadataScope;
import org.eclipse.daanse.sql.jdbc.api.MetadataScopeException;
import org.eclipse.daanse.sql.jdbc.api.meta.StructureInfo;
import org.eclipse.daanse.sql.jdbc.api.schema.TableDefinition;
import org.eclipse.daanse.sql.jdbc.impl.DatabaseServiceImpl;
import org.eclipse.daanse.sql.jdbc.record.schema.TableDefinitionRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.TableMetaDataRecord;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * A snapshot is read in one scope, as a whole. Where the connection may not read in the scope asked
 * for, the snapshot is read with the provider for the scope it may read in, and names both; asked
 * to be strict, it fails before reading. The schemas of the provider's scope replace those JDBC
 * lists, and the tables are read in these schemas.
 * <p>
 * The provider here sees two schemas, {@code VISIBLE} and {@code HIDDEN}; in {@code USER} only
 * {@code VISIBLE}. Its {@code DATABASE} scope is out of reach for the connection, as a database that
 * needs a right the connection lacks.
 */
class DatabaseServiceReadsInOneScopeH2Test {

    private static Connection connection;

    @BeforeAll
    static void setUp() throws Exception {
        connection = DriverManager.getConnection("jdbc:h2:mem:readsInOneScope;DB_CLOSE_DELAY=-1", "sa", "");
        try (Statement stmt = connection.createStatement()) {
            stmt.execute("CREATE SCHEMA VISIBLE");
            stmt.execute("CREATE TABLE VISIBLE.ORDERS (ID INT NOT NULL PRIMARY KEY)");
            stmt.execute("CREATE SCHEMA HIDDEN");
            stmt.execute("CREATE TABLE HIDDEN.SECRET (ID INT NOT NULL PRIMARY KEY)");
        }
    }

    @AfterAll
    static void tearDown() throws Exception {
        try (Statement stmt = connection.createStatement()) {
            stmt.execute("DROP ALL OBJECTS");
        }
        connection.close();
    }

    @Test
    void aConnectionThatMayNotReadTheWholeDatabaseIsReadInUserScope() throws SQLException {
        ScopedProvider database = new ScopedProvider(MetadataScope.DATABASE, false);

        StructureInfo structure = new DatabaseServiceImpl().createMetaInfo(connection, database).structureInfo();

        assertThat(structure.requestedScope()).isEqualTo(MetadataScope.DATABASE);
        assertThat(structure.scope()).isEqualTo(MetadataScope.USER);
        assertThat(database.reads).as("nothing read in the scope asked for").isZero();
        assertThat(structure.schemas()).extracting(SchemaReference::name).containsExactly("VISIBLE");
        assertThat(structure.tables()).extracting(t -> t.table().name()).containsExactly("ORDERS");
        assertThat(structure.primaryKeys()).extracting(k -> k.table().name()).containsExactly("ORDERS");
    }

    @Test
    void aStrictSnapshotFailsBeforeReading() throws SQLException {
        ScopedProvider database = new ScopedProvider(MetadataScope.DATABASE, false);

        assertThatThrownBy(() -> new DatabaseServiceImpl().createMetaInfo(connection, database, true))
                .isInstanceOfSatisfying(MetadataScopeException.class, e -> {
                    assertThat(e.product()).isEqualTo("H2");
                    assertThat(e.requested()).isEqualTo(MetadataScope.DATABASE);
                    assertThat(e.available()).isEqualTo(MetadataScope.USER);
                    assertThat(e.requirement()).isEqualTo(ScopedProvider.REQUIREMENT);
                    assertThat(e.getMessage()).contains(ScopedProvider.REQUIREMENT);
                });
        assertThat(database.reads).as("nothing read").isZero();
    }

    @Test
    void aConnectionThatMayReadTheWholeDatabaseIsReadInDatabaseScope() throws SQLException {
        ScopedProvider database = new ScopedProvider(MetadataScope.DATABASE, true);

        StructureInfo structure = new DatabaseServiceImpl().createMetaInfo(connection, database, true)
                .structureInfo();

        assertThat(structure.requestedScope()).isEqualTo(MetadataScope.DATABASE);
        assertThat(structure.scope()).isEqualTo(MetadataScope.DATABASE);
        assertThat(structure.schemas()).extracting(SchemaReference::name).containsExactly("VISIBLE", "HIDDEN");
        assertThat(structure.tables()).extracting(t -> t.table().name()).containsExactlyInAnyOrder("ORDERS",
                "SECRET");
    }

    /** The schemas of the provider's scope replace those JDBC lists, PUBLIC and INFORMATION_SCHEMA. */
    @Test
    void theUserScopeAskedForIsReadInIt() throws SQLException {
        StructureInfo structure = new DatabaseServiceImpl()
                .createMetaInfo(connection, new ScopedProvider(MetadataScope.USER, false), true).structureInfo();

        assertThat(structure.requestedScope()).isEqualTo(MetadataScope.USER);
        assertThat(structure.scope()).isEqualTo(MetadataScope.USER);
        assertThat(structure.schemas()).extracting(SchemaReference::name).containsExactly("VISIBLE");
        assertThat(structure.tables()).extracting(t -> t.table().name()).containsExactly("ORDERS");
    }

    @Test
    void aDatabaseThatReadsOneWayOnlyReportsTheScopeAskedFor() throws SQLException {
        StructureInfo structure = new DatabaseServiceImpl()
                .createMetaInfo(connection, new H2MetadataProvider(MetadataScope.USER), true).structureInfo();

        assertThat(structure.requestedScope()).isEqualTo(MetadataScope.USER);
        assertThat(structure.scope()).isEqualTo(MetadataScope.USER);
        assertThat(structure.tables()).extracting(t -> t.table().name()).contains("ORDERS", "SECRET");
    }

    /**
     * Without a provider, or with the one that serves nothing, JDBC shows what the connected user
     * sees: the snapshot says {@code USER} for both scopes, strict or not, whatever the user may see.
     */
    @Test
    void aSnapshotThroughJdbcAloneIsOneOfWhatTheUserSees() throws SQLException {
        DatabaseServiceImpl service = new DatabaseServiceImpl();

        List<StructureInfo> alone = List.of(service.createMetaInfo(connection).structureInfo(),
                service.createMetaInfo(connection, (name, system) -> true).structureInfo(),
                service.createMetaInfo(connection, MetadataProvider.EMPTY, true).structureInfo(),
                service.createMetaInfo(connection, MetadataProvider.EMPTY.withScope(MetadataScope.DATABASE))
                        .structureInfo());

        for (StructureInfo structure : alone) {
            assertThat(structure.requestedScope()).isEqualTo(MetadataScope.USER);
            assertThat(structure.scope()).isEqualTo(MetadataScope.USER);
            assertThat(structure.tables()).extracting(t -> t.table().name()).contains("ORDERS", "SECRET");
        }
    }

    /** The provider of the database reads the whole of it, as before. */
    @Test
    void theProviderOfTheDatabaseReadsItInDatabaseScope() throws SQLException {
        StructureInfo structure = new DatabaseServiceImpl()
                .createMetaInfo(connection, new H2MetadataProvider(), true).structureInfo();

        assertThat(structure.requestedScope()).isEqualTo(MetadataScope.DATABASE);
        assertThat(structure.scope()).isEqualTo(MetadataScope.DATABASE);
    }

    /**
     * Reads {@code VISIBLE} and {@code HIDDEN} in {@code DATABASE}, {@code VISIBLE} in {@code USER};
     * counts what it reads.
     */
    private static final class ScopedProvider implements MetadataProvider {

        static final String REQUIREMENT = "the right to read the whole catalog";

        private final MetadataScope scope;
        private final boolean mayReadDatabase;
        int reads;

        ScopedProvider(MetadataScope scope, boolean mayReadDatabase) {
            this.scope = scope;
            this.mayReadDatabase = mayReadDatabase;
        }

        @Override
        public MetadataProvider withScope(MetadataScope other) {
            return other == scope ? this : new ScopedProvider(other, mayReadDatabase);
        }

        @Override
        public MetadataScope scope() {
            return scope;
        }

        @Override
        public MetadataScope effectiveScope(Connection c) {
            return scope == MetadataScope.DATABASE && !mayReadDatabase ? MetadataScope.USER : scope;
        }

        @Override
        public String scopeRequirement() {
            return REQUIREMENT;
        }

        private List<String> schemas() {
            return scope == MetadataScope.DATABASE ? List.of("VISIBLE", "HIDDEN") : List.of("VISIBLE");
        }

        @Override
        public Optional<List<SchemaReference>> getAllSchemas(Connection c, String catalog) {
            reads++;
            return Optional.of(schemas().stream().map(name -> new SchemaReference(Optional.empty(), name)).toList());
        }

        @Override
        public Optional<List<TableDefinition>> getAllTableDefinitions(Connection c, String catalog,
                String schemaPattern, String tableNamePattern, String[] types) throws SQLException {
            reads++;
            List<TableDefinition> tables = new ArrayList<>();
            if (!schemas().contains(schemaPattern)) {
                return Optional.of(tables);
            }
            try (ResultSet rs = c.getMetaData().getTables(null, schemaPattern, tableNamePattern, types)) {
                while (rs.next()) {
                    TableReference table = new TableReference(
                            Optional.of(new SchemaReference(Optional.empty(), rs.getString("TABLE_SCHEM"))),
                            rs.getString("TABLE_NAME"), rs.getString("TABLE_TYPE"));
                    tables.add(new TableDefinitionRecord(table, new TableMetaDataRecord(Optional.empty(),
                            Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                            Optional.empty())));
                }
            }
            return Optional.of(tables);
        }
    }
}

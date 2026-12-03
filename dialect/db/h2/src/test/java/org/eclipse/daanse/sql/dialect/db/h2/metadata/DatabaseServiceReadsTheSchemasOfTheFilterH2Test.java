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

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import org.eclipse.daanse.sql.dialect.db.testsupport.SchemaCalls;
import org.eclipse.daanse.sql.jdbc.api.MetadataProvider;
import org.eclipse.daanse.sql.jdbc.api.SchemaFilter;
import org.eclipse.daanse.sql.jdbc.api.meta.MetaInfo;
import org.eclipse.daanse.sql.jdbc.api.meta.StructureInfo;
import org.eclipse.daanse.sql.jdbc.impl.DatabaseServiceImpl;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * A schema the filter leaves out is not read: no call names it, and the snapshot holds nothing of it.
 * What it holds of the other schemas is what a snapshot of everything holds of them. Two schemas with
 * the same kinds of objects: tables with keys, a unique and a check constraint, an index, a trigger,
 * a view, a sequence and a function.
 */
class DatabaseServiceReadsTheSchemasOfTheFilterH2Test {

    private static final SchemaFilter NOT_SECRET = SchemaFilter.byName(name -> !"SECRET".equals(name));

    private static Connection connection;

    @BeforeAll
    static void setUp() throws Exception {
        connection = DriverManager.getConnection("jdbc:h2:mem:schemaFilter;DB_CLOSE_DELAY=-1", "sa", "");
        try (Statement stmt = connection.createStatement()) {
            for (String schema : List.of("SHOP", "SECRET")) {
                stmt.execute("CREATE SCHEMA " + schema);
                stmt.execute("CREATE TABLE " + schema + ".PRODUCT (ID INT NOT NULL, CODE VARCHAR(20) NOT NULL,"
                        + " CONSTRAINT PK_" + schema + "_PRODUCT PRIMARY KEY (ID),"
                        + " CONSTRAINT UQ_" + schema + "_CODE UNIQUE (CODE))");
                stmt.execute("CREATE TABLE " + schema + ".ORDERS (ID INT NOT NULL, PRODUCT_ID INT, QTY INT,"
                        + " CONSTRAINT PK_" + schema + "_ORDERS PRIMARY KEY (ID),"
                        + " CONSTRAINT FK_" + schema + "_PRODUCT FOREIGN KEY (PRODUCT_ID) REFERENCES " + schema
                        + ".PRODUCT (ID), CONSTRAINT CK_" + schema + "_QTY CHECK (QTY > 0))");
                stmt.execute("CREATE INDEX " + schema + ".IX_" + schema + "_QTY ON " + schema + ".ORDERS (QTY)");
                stmt.execute("CREATE TRIGGER " + schema + ".TRG_" + schema + " AFTER INSERT ON " + schema
                        + ".ORDERS FOR EACH ROW CALL \"org.eclipse.daanse.sql.dialect.db.h2.metadata.CoreTestAuditTrigger\"");
                stmt.execute("CREATE VIEW " + schema + ".V_ORDERS AS SELECT ID, QTY FROM " + schema + ".ORDERS");
                stmt.execute("CREATE SEQUENCE " + schema + ".SEQ_" + schema);
                stmt.execute("CREATE ALIAS " + schema + ".F_" + schema + " FOR 'java.lang.System.currentTimeMillis'");
            }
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
    void aSchemaLeftOutIsNamedByNoCall() throws SQLException {
        SchemaCalls calls = new SchemaCalls();
        new DatabaseServiceImpl().createMetaInfo(calls.connection(connection), calls.provider(new H2MetadataProvider()),
                false, NOT_SECRET);

        assertThat(calls.calls()).isNotEmpty()
                .noneMatch(call -> "SECRET".equals(call.schema()) || "SECRET".equals(call.catalog()))
                .noneMatch(SchemaCalls.Call::unbound)
                .anyMatch(call -> "SHOP".equals(call.schema()));
    }

    @Test
    void theSnapshotHoldsNothingOfASchemaLeftOut() throws SQLException {
        MetaInfo info = new DatabaseServiceImpl().createMetaInfo(connection, new H2MetadataProvider(), false,
                NOT_SECRET);
        StructureInfo s = info.structureInfo();

        assertThat(s.schemas()).extracting(SchemaReference::name).contains("SHOP").doesNotContain("SECRET");
        assertThat(schemasOf(s.tables(), t -> t.table().schema())).doesNotContain("SECRET");
        assertThat(schemasOf(s.columns(), c -> c.column().table().flatMap(TableReference::schema)))
                .doesNotContain("SECRET");
        assertThat(schemasOf(s.primaryKeys(), k -> k.table().schema())).doesNotContain("SECRET");
        assertThat(schemasOf(s.importedKeys(), k -> k.foreignKeyColumn().table().flatMap(TableReference::schema)))
                .doesNotContain("SECRET");
        assertThat(schemasOf(s.uniqueConstraints(), c -> c.table().schema())).doesNotContain("SECRET");
        assertThat(schemasOf(s.checkConstraints(), c -> c.table().schema())).doesNotContain("SECRET");
        assertThat(schemasOf(info.indexInfos(), i -> i.tableReference().schema())).doesNotContain("SECRET");
        assertThat(schemasOf(s.triggers(), t -> t.table().schema())).doesNotContain("SECRET");
        assertThat(schemasOf(s.viewDefinitions(), v -> v.view().schema())).doesNotContain("SECRET");
        assertThat(schemasOf(s.sequences(), q -> q.reference().schema())).doesNotContain("SECRET");
        assertThat(schemasOf(s.functions(), f -> f.reference().schema())).doesNotContain("SECRET");
        assertThat(schemasOf(s.procedures(), p -> p.reference().schema())).doesNotContain("SECRET");
    }

    @Test
    void theOtherSchemasAreReadAsWhenAllAreRead() throws SQLException {
        MetaInfo all = new DatabaseServiceImpl().createMetaInfo(connection, new H2MetadataProvider());
        MetaInfo some = new DatabaseServiceImpl().createMetaInfo(connection, new H2MetadataProvider(), false,
                NOT_SECRET);
        StructureInfo a = all.structureInfo();
        StructureInfo s = some.structureInfo();

        assertThat(schemasOf(a.tables(), t -> t.table().schema())).contains("SECRET", "SHOP");
        assertThat(s.tables()).containsExactlyInAnyOrderElementsOf(notSecret(a.tables(), t -> t.table().schema()));
        assertThat(s.columns()).containsExactlyInAnyOrderElementsOf(
                notSecret(a.columns(), c -> c.column().table().flatMap(TableReference::schema)));
        assertThat(s.primaryKeys()).containsExactlyInAnyOrderElementsOf(notSecret(a.primaryKeys(),
                k -> k.table().schema()));
        assertThat(s.importedKeys()).containsExactlyInAnyOrderElementsOf(notSecret(a.importedKeys(),
                k -> k.foreignKeyColumn().table().flatMap(TableReference::schema)));
        assertThat(s.uniqueConstraints()).containsExactlyInAnyOrderElementsOf(notSecret(a.uniqueConstraints(),
                c -> c.table().schema()));
        assertThat(s.checkConstraints()).containsExactlyInAnyOrderElementsOf(notSecret(a.checkConstraints(),
                c -> c.table().schema()));
        assertThat(some.indexInfos()).containsExactlyInAnyOrderElementsOf(notSecret(all.indexInfos(),
                i -> i.tableReference().schema()));
        assertThat(s.triggers()).containsExactlyInAnyOrderElementsOf(notSecret(a.triggers(), t -> t.table().schema()));
        assertThat(s.viewDefinitions()).containsExactlyInAnyOrderElementsOf(notSecret(a.viewDefinitions(),
                v -> v.view().schema()));
        assertThat(s.sequences()).containsExactlyInAnyOrderElementsOf(notSecret(a.sequences(),
                q -> q.reference().schema()));
        assertThat(s.functions()).containsExactlyInAnyOrderElementsOf(notSecret(a.functions(),
                f -> f.reference().schema()));
        assertThat(s.schemas()).containsExactlyInAnyOrderElementsOf(
                a.schemas().stream().filter(schema -> !"SECRET".equals(schema.name())).toList());
    }

    @Test
    void theSchemasTheDatabaseKeepsForItselfAreLeftOutWithoutTheirNames() throws SQLException {
        SchemaCalls calls = new SchemaCalls();
        MetaInfo all = new DatabaseServiceImpl().createMetaInfo(connection, new H2MetadataProvider());
        MetaInfo own = new DatabaseServiceImpl().createMetaInfo(calls.connection(connection),
                calls.provider(new H2MetadataProvider()), false, (name, system) -> !system);

        assertThat(all.structureInfo().systemSchemas()).containsExactly("INFORMATION_SCHEMA");
        assertThat(schemasOf(all.structureInfo().tables(), t -> t.table().schema())).contains("INFORMATION_SCHEMA");
        assertThat(own.structureInfo().systemSchemas()).isEmpty();
        assertThat(own.structureInfo().schemas()).extracting(SchemaReference::name).contains("SHOP", "SECRET")
                .doesNotContain("INFORMATION_SCHEMA");
        assertThat(schemasOf(own.structureInfo().tables(), t -> t.table().schema()))
                .containsOnly("SHOP", "SECRET");
        assertThat(calls.calls()).noneMatch(call -> "INFORMATION_SCHEMA".equals(call.schema()));
    }

    @Test
    void aFilterThatLeavesOutEverySchemaReadsNone() throws SQLException {
        SchemaCalls calls = new SchemaCalls();
        StructureInfo none = new DatabaseServiceImpl().createMetaInfo(calls.connection(connection),
                calls.provider(new H2MetadataProvider()), false, (name, system) -> false).structureInfo();

        assertThat(none.schemas()).isEmpty();
        assertThat(none.tables()).isEmpty();
        assertThat(none.sequences()).isEmpty();
        assertThat(none.functions()).isEmpty();
        assertThat(calls.calls()).isEmpty();
    }

    @Test
    void throughJdbcAloneASchemaLeftOutIsNotReadEither() throws SQLException {
        SchemaCalls calls = new SchemaCalls();
        StructureInfo s = new DatabaseServiceImpl().createMetaInfo(calls.connection(connection), NOT_SECRET)
                .structureInfo();
        StructureInfo a = new DatabaseServiceImpl().createMetaInfo(connection).structureInfo();

        assertThat(calls.calls()).isNotEmpty().noneMatch(call -> "SECRET".equals(call.schema()))
                .noneMatch(SchemaCalls.Call::unbound);
        assertThat(s.tables()).containsExactlyInAnyOrderElementsOf(notSecret(a.tables(), t -> t.table().schema()));
        assertThat(s.columns()).containsExactlyInAnyOrderElementsOf(
                notSecret(a.columns(), c -> c.column().table().flatMap(TableReference::schema)));
        assertThat(s.primaryKeys()).containsExactlyInAnyOrderElementsOf(notSecret(a.primaryKeys(),
                k -> k.table().schema()));
        assertThat(s.schemas()).extracting(SchemaReference::name).doesNotContain("SECRET");
    }

    @Test
    void withoutAFilterEverySchemaIsRead() throws SQLException {
        MetadataProvider provider = new H2MetadataProvider();
        StructureInfo s = new DatabaseServiceImpl().createMetaInfo(connection, provider).structureInfo();

        assertThat(s.schemas()).extracting(SchemaReference::name).contains("SHOP", "SECRET", "INFORMATION_SCHEMA");
        assertThat(schemasOf(s.sequences(), q -> q.reference().schema())).contains("SHOP", "SECRET");
    }

    private static <T> List<String> schemasOf(List<T> objects, Function<T, Optional<SchemaReference>> schemaOf) {
        return objects.stream().map(schemaOf).map(o -> o.map(SchemaReference::name).orElse(null)).distinct()
                .toList();
    }

    private static <T> List<T> notSecret(List<T> objects, Function<T, Optional<SchemaReference>> schemaOf) {
        return objects.stream()
                .filter(o -> !schemaOf.apply(o).map(SchemaReference::name).filter("SECRET"::equals).isPresent())
                .toList();
    }
}

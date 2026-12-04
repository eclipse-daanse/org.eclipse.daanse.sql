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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.jdbc.api.MetadataProvider;
import org.eclipse.daanse.sql.jdbc.api.MetadataProviders;
import org.eclipse.daanse.sql.jdbc.api.MetadataScope;
import org.eclipse.daanse.sql.jdbc.api.MetadataScopeException;
import org.eclipse.daanse.sql.jdbc.api.SnapshotBuilder;
import org.eclipse.daanse.sql.jdbc.api.meta.MetaInfo;
import org.eclipse.daanse.sql.jdbc.api.meta.StructureInfo;
import org.eclipse.daanse.sql.jdbc.api.schema.ImportedKey;
import org.eclipse.daanse.sql.jdbc.api.schema.TableDefinition;
import org.eclipse.daanse.sql.jdbc.record.meta.StructureInfoRecord;
import org.eclipse.daanse.sql.model.schema.CatalogReference;
import org.eclipse.daanse.sql.model.schema.ColumnDefinition;
import org.eclipse.daanse.sql.model.schema.PrimaryKey;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A provider and the resolver by product name read the whole database, {@link MetadataScope#DATABASE},
 * unless another scope was asked for. A snapshot that names no scope, and the provider that serves
 * nothing, claim no more than what the connected user sees, {@link MetadataScope#USER}.
 */
class MetadataScopeDefaultsTest {

    @Test
    void aProviderReadsInDatabaseScopeAndNeedsNoRightOfItsOwn() throws SQLException {
        MetadataProvider provider = new MetadataProvider() {
        };

        assertThat(provider.scope()).isEqualTo(MetadataScope.DATABASE);
        assertThat(provider.effectiveScope(null)).isEqualTo(MetadataScope.DATABASE);
        assertThat(provider.scopeRequirement()).isEqualTo("none");
        assertThat(provider.getAllSchemas(null, null)).isEmpty();
    }

    @Test
    void aProviderThatReadsOneWayOnlyIsItselfInEveryScope() {
        assertThat(MetadataProvider.EMPTY.withScope(MetadataScope.USER)).isSameAs(MetadataProvider.EMPTY);
    }

    /** It reads through JDBC, which shows what the connected user sees, asked for a scope or not. */
    @Test
    void theProviderThatServesNothingReadsInUserScope() throws SQLException {
        MetadataProvider empty = MetadataProvider.EMPTY.withScope(MetadataScope.DATABASE);

        assertThat(empty).isSameAs(MetadataProvider.EMPTY);
        assertThat(empty.scope()).isEqualTo(MetadataScope.USER);
        assertThat(empty.effectiveScope(null)).isEqualTo(MetadataScope.USER);
    }

    @Test
    void aStructureInfoWithoutScopesWasAskedForAndReadInUserScope() {
        StructureInfo plain = new StructureInfo() {
            @Override
            public List<CatalogReference> catalogs() {
                return List.of();
            }

            @Override
            public List<SchemaReference> schemas() {
                return List.of();
            }

            @Override
            public List<TableDefinition> tables() {
                return List.of();
            }

            @Override
            public List<ColumnDefinition> columns() {
                return List.of();
            }

            @Override
            public List<ImportedKey> importedKeys() {
                return List.of();
            }

            @Override
            public List<PrimaryKey> primaryKeys() {
                return List.of();
            }
        };

        assertThat(plain.requestedScope()).isEqualTo(MetadataScope.USER);
        assertThat(plain.scope()).isEqualTo(MetadataScope.USER);
    }

    @Test
    void theRecordBuiltWithoutScopesWasAskedForAndReadInUserScope() {
        StructureInfoRecord withSynonyms = new StructureInfoRecord(List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        StructureInfoRecord plainJdbc = new StructureInfoRecord(List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of());

        for (StructureInfoRecord record : List.of(withSynonyms, plainJdbc)) {
            assertThat(record.requestedScope()).isEqualTo(MetadataScope.USER);
            assertThat(record.scope()).isEqualTo(MetadataScope.USER);
        }
    }

    @Test
    void theRecordKeepsBothScopes() {
        StructureInfoRecord record = new StructureInfoRecord(List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                MetadataScope.DATABASE, MetadataScope.USER);

        assertThat(record.requestedScope()).isEqualTo(MetadataScope.DATABASE);
        assertThat(record.scope()).isEqualTo(MetadataScope.USER);
    }

    @Test
    void theProviderOfAProductReadsInDatabaseScopeUnlessAskedOtherwise() {
        assertThat(MetadataProviders.forProductName("PostgreSQL").orElseThrow().scope())
                .isEqualTo(MetadataScope.DATABASE);
        assertThat(MetadataProviders.forProductName("no such database", MetadataScope.USER)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({ "Oracle, OracleMetadataProvider", "PostgreSQL, PostgreSqlMetadataProvider",
            "Microsoft SQL Server, MicrosoftSqlServerMetadataProvider", "MySQL, MySqlMetadataProvider",
            "MariaDB, MariaDbMetadataProvider", "H2, H2MetadataProvider", "DuckDB, DuckDbMetadataProvider" })
    void theProviderOfEachProductReadsInTheScopeAskedFor(String product, String providerClass) {
        MetadataProvider user = MetadataProviders.forProductName(product, MetadataScope.USER).orElseThrow();

        assertThat(user.getClass().getSimpleName()).isEqualTo(providerClass);
        assertThat(user.scope()).isEqualTo(MetadataScope.USER);
        assertThat(user.withScope(MetadataScope.USER)).isSameAs(user);
        MetadataProvider database = user.withScope(MetadataScope.DATABASE);
        assertThat(database.getClass()).isEqualTo(user.getClass());
        assertThat(database.scope()).isEqualTo(MetadataScope.DATABASE);
        assertThat(MetadataProviders.forProductName(product).orElseThrow().scope()).isEqualTo(MetadataScope.DATABASE);
    }

    /**
     * A snapshot builder of its own checks the scope before it reads, where asked to be strict: the
     * exception names the product, both scopes and the right that is missing. Without strict, it
     * reads.
     */
    @Test
    void aStrictSnapshotFailsBeforeReadingWhereTheConnectionMayNotReadTheScope() throws SQLException {
        MetadataProvider restricted = new MetadataProvider() {
            @Override
            public MetadataScope effectiveScope(Connection connection) {
                return MetadataScope.USER;
            }

            @Override
            public String scopeRequirement() {
                return "the right to read the catalog";
            }
        };
        int[] reads = { 0 };
        SnapshotBuilder builder = new SnapshotBuilder() {
            @Override
            public MetaInfo createMetaInfo(DataSource dataSource) {
                throw new UnsupportedOperationException();
            }

            @Override
            public MetaInfo createMetaInfo(Connection connection) {
                reads[0]++;
                return null;
            }
        };
        try (Connection connection = DriverManager.getConnection("jdbc:h2:mem:scope")) {
            assertThatThrownBy(() -> builder.createMetaInfo(connection, restricted, true))
                    .isInstanceOfSatisfying(MetadataScopeException.class, e -> {
                        assertThat(e.product()).isEqualTo("H2");
                        assertThat(e.requested()).isEqualTo(MetadataScope.DATABASE);
                        assertThat(e.available()).isEqualTo(MetadataScope.USER);
                        assertThat(e.requirement()).isEqualTo("the right to read the catalog");
                        assertThat(e.getMessage()).contains("H2", "DATABASE", "the right to read the catalog");
                    });
            assertThat(reads[0]).as("nothing read").isZero();

            builder.createMetaInfo(connection, restricted, false);
            assertThat(reads[0]).as("read without strict").isOne();
        }
    }
}

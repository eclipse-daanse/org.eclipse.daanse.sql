/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *   SmartCity Jena - initial
 *   Stefan Bischof (bipolis.org) - initial
 */
package org.eclipse.daanse.sql.jdbc.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.eclipse.daanse.sql.jdbc.api.MetadataProvider;
import org.eclipse.daanse.sql.jdbc.api.MetadataProviderFactory;
import org.eclipse.daanse.sql.jdbc.api.MetadataScope;

/**
 * Static resolver over the engine {@link MetadataProviderFactory} implementations for
 * non-OSGi consumers (e.g. CWM snapshot code): picks the engine-specific
 * {@link MetadataProvider} by database product name. MariaDB is checked BEFORE MySQL —
 * a MariaDB server on the MySQL driver may report "MySQL", the reverse never happens.
 */
public final class MetadataProviders {

    private static final List<MetadataProviderFactory> FACTORIES = List.of(
        new MariaDbMetadataProviderFactory(),
        new MySqlMetadataProviderFactory(),
        new PostgreSqlMetadataProviderFactory(),
        new MicrosoftSqlServerMetadataProviderFactory(),
        new OracleMetadataProviderFactory(),
        new H2MetadataProviderFactory(),
        new DuckDbMetadataProviderFactory());

    private MetadataProviders() {
    }

    /**
     * The provider for a database product, reading in {@link MetadataScope#DATABASE}.
     *
     * @param databaseProductName as {@code DatabaseMetaData.getDatabaseProductName()} reports it
     * @return the provider, or empty where no provider serves the product
     */
    public static Optional<MetadataProvider> forProductName(String databaseProductName) {
        return forProductName(databaseProductName, MetadataScope.DATABASE);
    }

    /**
     * The provider for a database product, for {@code scope}, as
     * {@link MetadataProviderFactory#createProvider(MetadataScope)} creates it.
     *
     * @param databaseProductName as {@code DatabaseMetaData.getDatabaseProductName()} reports it
     * @param scope               the scope to read in
     * @return the provider, or empty where no provider serves the product
     */
    public static Optional<MetadataProvider> forProductName(String databaseProductName, MetadataScope scope) {
        Objects.requireNonNull(scope, "scope");
        return FACTORIES.stream()
            .filter(f -> f.supports(databaseProductName))
            .findFirst()
            .map(factory -> factory.createProvider(scope));
    }

    /**
     * Resolves via {@code connection.getMetaData().getDatabaseProductName()}, reading in
     * {@link MetadataScope#DATABASE}.
     */
    public static Optional<MetadataProvider> forConnection(Connection connection) throws SQLException {
        return forConnection(connection, MetadataScope.DATABASE);
    }

    /**
     * Resolves via {@code connection.getMetaData().getDatabaseProductName()}, for {@code scope}.
     *
     * @param connection the connection whose database is read
     * @param scope      the scope to read in
     * @return the provider, or empty where no provider serves the database
     * @throws SQLException on database access error
     */
    public static Optional<MetadataProvider> forConnection(Connection connection, MetadataScope scope)
            throws SQLException {
        return forProductName(connection.getMetaData().getDatabaseProductName(), scope);
    }
}

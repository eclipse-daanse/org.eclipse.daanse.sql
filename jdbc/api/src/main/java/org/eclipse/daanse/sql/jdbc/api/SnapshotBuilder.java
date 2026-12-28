/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.daanse.sql.jdbc.api;

import java.sql.Connection;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.jdbc.api.meta.MetaInfo;

/**
 * Captures a {@link MetaInfo} snapshot from a JDBC source. Narrow facet of
 * {@link DatabaseService} for callers that only need the snapshot path.
 */
public interface SnapshotBuilder {

    /**
     * A snapshot read through JDBC alone, as {@link #createMetaInfo(Connection)} reads it.
     *
     * @param dataSource pooled or unpooled source from which a {@link Connection}
     *                   is borrowed and immediately released
     * @return MetaInfo snapshot
     * @throws SQLException on database access error
     */
    MetaInfo createMetaInfo(DataSource dataSource) throws SQLException;

    /**
     * A snapshot read through JDBC alone, asked for and read in {@link MetadataScope#USER}: the driver
     * shows what the connected user sees. Without a {@link MetadataProvider} only the type codes of
     * {@link java.sql.Types} are known: a code the driver reports of its own is read as
     * {@link java.sql.JDBCType#OTHER} and logged as unknown ({@link JdbcTypeCodes}).
     *
     * @param connection caller-managed connection (not closed by this method)
     * @return MetaInfo snapshot
     * @throws SQLException on database access error
     */
    MetaInfo createMetaInfo(Connection connection) throws SQLException;

    /**
     * @param dataSource       pooled or unpooled source
     * @param metadataProvider dialect-specific override; default implementation
     *                         ignores it and delegates to
     *                         {@link #createMetaInfo(DataSource)}
     * @return MetaInfo snapshot
     * @throws SQLException on database access error
     */
    default MetaInfo createMetaInfo(DataSource dataSource, MetadataProvider metadataProvider) throws SQLException {
        return createMetaInfo(dataSource);
    }

    /**
     * @param connection       caller-managed connection (not closed by this method)
     * @param metadataProvider dialect-specific override; default implementation
     *                         ignores it and delegates to
     *                         {@link #createMetaInfo(Connection)}
     * @return MetaInfo snapshot
     * @throws SQLException on database access error
     */
    default MetaInfo createMetaInfo(Connection connection, MetadataProvider metadataProvider) throws SQLException {
        return createMetaInfo(connection);
    }

    /**
     * A snapshot in the scope of {@code metadataProvider} ({@link MetadataProvider#scope()}). Where
     * the connection may not read in that scope ({@link MetadataProvider#effectiveScope(Connection)}),
     * the snapshot is read as a whole in the scope the connection may read, and
     * {@link org.eclipse.daanse.sql.jdbc.api.meta.StructureInfo#requestedScope()} and
     * {@link org.eclipse.daanse.sql.jdbc.api.meta.StructureInfo#scope()} tell the two apart; with
     * {@code strict}, a {@link MetadataScopeException} is thrown instead, before anything is read.
     * The default implementation checks the scope and delegates to
     * {@link #createMetaInfo(Connection, MetadataProvider)}.
     *
     * @param connection       caller-managed connection (not closed by this method)
     * @param metadataProvider dialect-specific provider, in the scope to read in
     * @param strict           whether to fail instead of reading in another scope
     * @return MetaInfo snapshot
     * @throws MetadataScopeException where {@code strict} and the connection may not read in the
     *                                scope of {@code metadataProvider}
     * @throws SQLException           on database access error
     */
    default MetaInfo createMetaInfo(Connection connection, MetadataProvider metadataProvider, boolean strict)
            throws SQLException {
        if (strict) {
            MetadataScope effective = metadataProvider.effectiveScope(connection);
            if (effective != metadataProvider.scope()) {
                throw new MetadataScopeException(connection.getMetaData().getDatabaseProductName(),
                        metadataProvider.scope(), effective, metadataProvider.scopeRequirement());
            }
        }
        return createMetaInfo(connection, metadataProvider);
    }

    /**
     * As {@link #createMetaInfo(Connection, MetadataProvider, boolean)}, reading only the schemas
     * {@code schemas} accepts. A schema it rejects is not read: the database is not asked for its
     * tables, columns, keys, indexes, constraints, triggers, routines, sequences or the grants on them,
     * and the snapshot holds none of them, nor the schema in
     * {@link org.eclipse.daanse.sql.jdbc.api.meta.StructureInfo#schemas()}. What belongs to no schema,
     * the users and roles and their memberships, is read as before, and so is a table without a schema.
     * <p>
     * The default implementation reads every schema, as
     * {@link #createMetaInfo(Connection, MetadataProvider, boolean)} does.
     *
     * @param connection       caller-managed connection (not closed by this method)
     * @param metadataProvider dialect-specific provider, in the scope to read in
     * @param strict           whether to fail instead of reading in another scope
     * @param schemas          the schemas to read
     * @return MetaInfo snapshot
     * @throws MetadataScopeException where {@code strict} and the connection may not read in the
     *                                scope of {@code metadataProvider}
     * @throws SQLException           on database access error
     */
    default MetaInfo createMetaInfo(Connection connection, MetadataProvider metadataProvider, boolean strict,
            SchemaFilter schemas) throws SQLException {
        return createMetaInfo(connection, metadataProvider, strict);
    }

    /**
     * As {@link #createMetaInfo(Connection, MetadataProvider, boolean, SchemaFilter)}, on up to
     * {@code parallelism} connections at once: {@code connection} and as many more of {@code further}.
     * A step that asks schema by schema or table by table asks on all of them; its parts are joined in
     * the order they are asked for, so the snapshot is the one a reading on {@code connection} alone
     * gives. The further connections are opened when a step first needs them and closed before this
     * returns; a pool must give that many at once, and where {@code further} gives fewer, the reading
     * goes on with those it gave. Every connection of {@code further} must reach the database of
     * {@code connection} as its user: a source that opens a private in-memory database per connection
     * must not be given.
     * <p>
     * The default implementation reads on {@code connection} alone.
     *
     * @param connection       caller-managed connection (not closed by this method)
     * @param metadataProvider dialect-specific provider, in the scope to read in
     * @param strict           whether to fail instead of reading in another scope
     * @param schemas          the schemas to read
     * @param further          where the further connections come from; {@code null}: none
     * @param parallelism      how many connections are read on at most, {@code 1} or more
     * @return MetaInfo snapshot
     * @throws IllegalArgumentException where {@code parallelism} is less than {@code 1}
     * @throws MetadataScopeException   where {@code strict} and the connection may not read in the
     *                                  scope of {@code metadataProvider}
     * @throws SQLException             on database access error
     */
    default MetaInfo createMetaInfo(Connection connection, MetadataProvider metadataProvider, boolean strict,
            SchemaFilter schemas, DataSource further, int parallelism) throws SQLException {
        if (parallelism < 1) {
            throw new IllegalArgumentException("parallelism " + parallelism + " is less than 1");
        }
        return createMetaInfo(connection, metadataProvider, strict, schemas);
    }

    /**
     * As {@link #createMetaInfo(Connection)}, through the JDBC metadata alone, reading only the schemas
     * {@code schemas} accepts, as {@link #createMetaInfo(Connection, MetadataProvider, boolean, SchemaFilter)}
     * describes. Without a provider no schema counts as one the database keeps for itself. The default
     * implementation reads every schema, as {@link #createMetaInfo(Connection)} does.
     *
     * @param connection caller-managed connection (not closed by this method)
     * @param schemas    the schemas to read
     * @return MetaInfo snapshot
     * @throws SQLException on database access error
     */
    default MetaInfo createMetaInfo(Connection connection, SchemaFilter schemas) throws SQLException {
        return createMetaInfo(connection);
    }

    /**
     * As {@link #createMetaInfo(Connection, MetadataProvider, boolean)}, on a connection borrowed
     * from {@code dataSource} and released at once.
     *
     * @param dataSource       pooled or unpooled source
     * @param metadataProvider dialect-specific provider, in the scope to read in
     * @param strict           whether to fail instead of reading in another scope
     * @return MetaInfo snapshot
     * @throws SQLException on database access error
     */
    default MetaInfo createMetaInfo(DataSource dataSource, MetadataProvider metadataProvider, boolean strict)
            throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            return createMetaInfo(connection, metadataProvider, strict);
        }
    }
}

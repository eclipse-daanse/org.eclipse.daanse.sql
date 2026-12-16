/*
* Copyright (c) 2024 Contributors to the Eclipse Foundation.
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
package org.eclipse.daanse.sql.jdbc.api;

import java.sql.Connection;
import java.sql.JDBCType;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.eclipse.daanse.sql.jdbc.api.meta.IndexInfo;
import org.eclipse.daanse.sql.jdbc.api.meta.TypeInfo;
import org.eclipse.daanse.sql.jdbc.api.schema.BestRowIdentifier;
import org.eclipse.daanse.sql.model.schema.CatalogReference;
import org.eclipse.daanse.sql.jdbc.api.schema.CheckConstraint;
import org.eclipse.daanse.sql.model.schema.ColumnDefinition;
import org.eclipse.daanse.sql.jdbc.api.schema.ColumnPrivilege;
import org.eclipse.daanse.sql.jdbc.api.schema.DatabasePrincipal;
import org.eclipse.daanse.sql.jdbc.api.schema.Function;
import org.eclipse.daanse.sql.jdbc.api.schema.FunctionColumn;
import org.eclipse.daanse.sql.jdbc.api.schema.ImportedKey;
import org.eclipse.daanse.sql.jdbc.api.schema.MaterializedView;
import org.eclipse.daanse.sql.jdbc.api.schema.ObjectPrivilege;
import org.eclipse.daanse.sql.jdbc.api.schema.Partition;
import org.eclipse.daanse.sql.model.schema.PrimaryKey;
import org.eclipse.daanse.sql.jdbc.api.schema.Procedure;
import org.eclipse.daanse.sql.jdbc.api.schema.ProcedureColumn;
import org.eclipse.daanse.sql.jdbc.api.schema.PseudoColumn;
import org.eclipse.daanse.sql.jdbc.api.schema.RoleMembership;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.jdbc.api.schema.Sequence;
import org.eclipse.daanse.sql.jdbc.api.schema.SuperTable;
import org.eclipse.daanse.sql.jdbc.api.schema.Synonym;
import org.eclipse.daanse.sql.jdbc.api.schema.SuperType;
import org.eclipse.daanse.sql.jdbc.api.schema.TableDefinition;
import org.eclipse.daanse.sql.jdbc.api.schema.TablePrivilege;
import org.eclipse.daanse.sql.model.schema.Trigger;
import org.eclipse.daanse.sql.jdbc.api.schema.UniqueConstraint;
import org.eclipse.daanse.sql.jdbc.api.schema.UserDefinedType;
import org.eclipse.daanse.sql.jdbc.api.schema.VersionColumn;
import org.eclipse.daanse.sql.jdbc.api.schema.ViewDefinition;

/**
 * Reads the metadata of one database engine from its system catalog, where JDBC's
 * {@link java.sql.DatabaseMetaData} reads too little or too slowly. A method that returns
 * {@link Optional#empty()} leaves the reading to JDBC.
 * <p>
 * A provider reads in one {@link MetadataScope}: the whole database ({@link MetadataScope#DATABASE},
 * the default) or what the connected user may see ({@link MetadataScope#USER}). The scope is a
 * property of the provider, not of a method: {@link #withScope(MetadataScope)} gives the provider for
 * another scope, and every method of it reads in that scope. In {@link MetadataScope#DATABASE} a
 * method may need rights the connection lacks; {@link #effectiveScope(Connection)} says beforehand
 * whether it has them.
 */
public interface MetadataProvider {

    /**
     * No-op provider that returns {@link Optional#empty()} for every query, forcing
     * callers of {@link MetaDataQueries} modern methods to fall back to the JDBC
     * path. Use when the dialect has no precomputed metadata to serve. It reads in
     * {@link MetadataScope#USER} only, as JDBC shows what the connected user sees.
     */
    MetadataProvider EMPTY = new MetadataProvider() {
        @Override
        public MetadataScope scope() {
            return MetadataScope.USER;
        }
    };

    /**
     * This provider reading in {@code scope}. A provider that reads one way only, or is in
     * {@code scope} already, returns itself.
     *
     * @param scope the scope to read in
     * @return the provider for {@code scope}
     */
    default MetadataProvider withScope(MetadataScope scope) {
        return this;
    }

    /**
     * The scope this provider was asked to read in.
     *
     * @return the scope {@link #withScope(MetadataScope)} gave it; {@link MetadataScope#DATABASE} by
     *         default and for a provider that reads one way only
     */
    default MetadataScope scope() {
        return MetadataScope.DATABASE;
    }

    /**
     * The scope this provider reads in on {@code connection}: the one it was asked for, or
     * {@link MetadataScope#USER} where {@link MetadataScope#DATABASE} was asked for and the
     * connection may not read what that needs ({@link #scopeRequirement()}). Asked once before a
     * snapshot, which is then read in the scope given, as a whole.
     *
     * @param connection the connection to read through
     * @return the scope the connection may read in
     * @throws SQLException on database access error
     */
    default MetadataScope effectiveScope(Connection connection) throws SQLException {
        return scope();
    }

    /**
     * The right a connection needs to read in {@link MetadataScope#DATABASE}, in words, as a message
     * names it: {@code "none"} where every connection may.
     *
     * @return the right, such as {@code "SELECT_CATALOG_ROLE or SELECT ANY DICTIONARY"}
     */
    default String scopeRequirement() {
        return "none";
    }

    /**
     * The JDBC type of {@code vendorTypeCode}, a type code that the driver of this provider's database
     * reports in its metadata beyond those of {@link java.sql.Types}, as the {@code DATA_TYPE} of
     * {@link java.sql.DatabaseMetaData#getColumns} or {@link java.sql.DatabaseMetaData#getTypeInfo}.
     * A provider knows the codes of the driver of its own product only, as another driver may give the
     * same number another meaning; it is asked only for a code {@link JDBCType#valueOf(int)} does not
     * know ({@link JdbcTypeCodes}), so that it cannot change the meaning of a standard one. By default
     * it knows none.
     *
     * @param vendorTypeCode a type code outside {@link java.sql.Types}
     * @return its JDBC type, {@link JDBCType#OTHER} for a code of the driver that has no JDBC type of
     *         its own; empty for a code the provider does not know
     */
    default Optional<JDBCType> jdbcTypeOf(int vendorTypeCode) {
        return Optional.empty();
    }

    /**
     * @param catalog the catalog name, or null
     * @return the index info list, or Optional.empty() to fall back to standard
     *         JDBC
     * @throws SQLException on database access error
     */
    default Optional<List<IndexInfo>> getAllIndexInfo(Connection connection, String catalog, String schema)
            throws SQLException {
        return Optional.empty();
    }

    /**
     * @param catalog the catalog name, or null
     * @return the index info list, or Optional.empty() to fall back to standard
     *         JDBC
     * @throws SQLException on database access error
     */
    default Optional<List<IndexInfo>> getIndexInfo(Connection connection, String catalog, String schema,
            String tableName) throws SQLException {
        return Optional.empty();
    }

    /**
     * @param catalog the catalog name, or null
     * @return the primary key list, or Optional.empty() to fall back to standard
     *         JDBC
     * @throws SQLException on database access error
     */
    default Optional<List<PrimaryKey>> getAllPrimaryKeys(Connection connection, String catalog, String schema)
            throws SQLException {
        return Optional.empty();
    }

    /**
     * @param catalog the catalog name, or null
     * @return the imported key list, or Optional.empty() to fall back to standard
     *         JDBC
     * @throws SQLException on database access error
     */
    default Optional<List<ImportedKey>> getAllImportedKeys(Connection connection, String catalog, String schema)
            throws SQLException {
        return Optional.empty();
    }

    /**
     * @param catalog the catalog name, or null
     * @throws SQLException on database access error
     */
    default List<Trigger> getAllTriggers(Connection connection, String catalog, String schema) throws SQLException {
        return List.of();
    }

    /**
     * @param catalog the catalog name, or null
     * @throws SQLException on database access error
     */
    default List<Trigger> getTriggers(Connection connection, String catalog, String schema, String tableName)
            throws SQLException {
        return List.of();
    }

    /**
     * @param catalog the catalog name, or null
     * @throws SQLException on database access error
     */
    default List<Sequence> getAllSequences(Connection connection, String catalog, String schema) throws SQLException {
        return List.of();
    }

    /**
     * Synonyms (aliases) owned by the schema. Dialects that know public synonyms
     * include only those pointing into the schema, not every public synonym of the
     * database.
     *
     * @param catalog the catalog name, or null
     * @param schema  the schema name, or null for the connection's current schema
     * @return the synonyms — empty when the engine has no synonyms or the loader is
     *         not implemented for this dialect
     * @throws SQLException on database access error
     */
    default List<Synonym> getAllSynonyms(Connection connection, String catalog, String schema) throws SQLException {
        return List.of();
    }

    /**
     * @param catalog the catalog name, or null
     * @return the partition list — empty when the engine has no partitions or the
     *         loader is not implemented for this dialect
     * @throws SQLException on database access error
     */
    default List<Partition> getAllPartitions(Connection connection, String catalog, String schema) throws SQLException {
        return List.of();
    }

    /**
     * @param catalog the catalog name, or null
     * @param table   the table name (must not be null)
     * @return partitions of the table — empty when the table is not partitioned
     * @throws SQLException on database access error
     */
    default List<Partition> getPartitions(Connection connection, String catalog, String schema, String table)
            throws SQLException {
        List<Partition> all = getAllPartitions(connection, catalog, schema);
        if (all.isEmpty()) {
            return List.of();
        }
        List<Partition> result = new ArrayList<>();
        for (Partition p : all) {
            if (table.equals(p.table().name())) {
                result.add(p);
            }
        }
        return List.copyOf(result);
    }

    /**
     * @param catalog the catalog name, or null
     * @throws SQLException on database access error
     */
    default List<CheckConstraint> getAllCheckConstraints(Connection connection, String catalog, String schema)
            throws SQLException {
        return List.of();
    }

    /**
     * @param catalog the catalog name, or null
     * @throws SQLException on database access error
     */
    default List<CheckConstraint> getCheckConstraints(Connection connection, String catalog, String schema,
            String tableName) throws SQLException {
        return List.of();
    }

    /**
     * @param catalog the catalog name, or null
     * @throws SQLException on database access error
     */
    default List<UniqueConstraint> getAllUniqueConstraints(Connection connection, String catalog, String schema)
            throws SQLException {
        return List.of();
    }

    /**
     * @param catalog the catalog name, or null
     * @throws SQLException on database access error
     */
    default List<UniqueConstraint> getUniqueConstraints(Connection connection, String catalog, String schema,
            String tableName) throws SQLException {
        return List.of();
    }

    /**
     * @param catalog the catalog name, or null
     * @throws SQLException on database access error
     */
    default List<UserDefinedType> getAllUserDefinedTypes(Connection connection, String catalog, String schema)
            throws SQLException {
        return List.of();
    }

    /**
     * @param catalog the catalog name, or null
     * @throws SQLException on database access error
     */
    default List<ViewDefinition> getAllViewDefinitions(Connection connection, String catalog, String schema)
            throws SQLException {
        return List.of();
    }

    /**
     * @param catalog the catalog name, or null
     * @throws SQLException on database access error
     */
    default List<MaterializedView> getAllMaterializedViews(Connection connection, String catalog, String schema)
            throws SQLException {
        return List.of();
    }

    /**
     * @param catalog the catalog name, or null
     * @throws SQLException on database access error
     */
    default List<Procedure> getAllProcedures(Connection connection, String catalog, String schema) throws SQLException {
        return List.of();
    }

    /**
     * @param catalog the catalog name, or null
     * @throws SQLException on database access error
     */
    default List<Function> getAllFunctions(Connection connection, String catalog, String schema) throws SQLException {
        return List.of();
    }

    /** Bulk alternative to {@link java.sql.DatabaseMetaData#getCatalogs()}. */
    default Optional<List<CatalogReference>> getAllCatalogs(Connection connection) throws SQLException {
        return Optional.empty();
    }

    /**
     * Bulk alternative to
     * {@link java.sql.DatabaseMetaData#getSchemas(String, String)}: the schemas of the provider's
     * scope, in a database that keeps its schemas as catalogs (MySQL, MariaDB) these catalogs. A
     * snapshot reads the tables, routines and grants of these schemas; empty leaves the list to JDBC.
     *
     * @param catalog the catalog name, or {@code null} for the database of the connection
     */
    default Optional<List<SchemaReference>> getAllSchemas(Connection connection, String catalog) throws SQLException {
        return Optional.empty();
    }

    /**
     * The schemas the database keeps for itself: its dictionary, its information schema, the schemas
     * of its own components. Named as {@link #getAllSchemas} names a schema, in a database that keeps
     * its schemas as catalogs (MySQL, MariaDB) these catalogs. The set may name a schema the
     * connection does not see. Empty where the provider does not know them: then no schema counts as
     * one.
     *
     * @throws SQLException on database access error
     */
    default Set<String> getSystemSchemas(Connection connection) throws SQLException {
        return Set.of();
    }

    /** Bulk alternative to {@link java.sql.DatabaseMetaData#getTableTypes()}. */
    default Optional<List<String>> getAllTableTypes(Connection connection) throws SQLException {
        return Optional.empty();
    }

    /**
     * Bulk alternative to
     * {@link java.sql.DatabaseMetaData#getTables(String, String, String, String[])}.
     */
    default Optional<List<TableDefinition>> getAllTableDefinitions(Connection connection, String catalog,
            String schemaPattern, String tableNamePattern, String[] types) throws SQLException {
        return Optional.empty();
    }

    /**
     * Bulk alternative to
     * {@link java.sql.DatabaseMetaData#getColumns(String, String, String, String)}.
     */
    default Optional<List<ColumnDefinition>> getAllColumnDefinitions(Connection connection, String catalog,
            String schemaPattern, String tableNamePattern, String columnNamePattern) throws SQLException {
        return Optional.empty();
    }

    /** Bulk alternative to {@link java.sql.DatabaseMetaData#getTypeInfo()}. */
    default Optional<List<TypeInfo>> getAllTypeInfo(Connection connection) throws SQLException {
        return Optional.empty();
    }

    /**
     * Bulk alternative to
     * {@link java.sql.DatabaseMetaData#getExportedKeys(String, String, String)}
     * over a schema.
     */
    default Optional<List<ImportedKey>> getAllExportedKeys(Connection connection, String catalog, String schema)
            throws SQLException {
        return Optional.empty();
    }

    /**
     * Per-table alternative to
     * {@link java.sql.DatabaseMetaData#getExportedKeys(String, String, String)}.
     */
    default Optional<List<ImportedKey>> getExportedKeys(Connection connection, String catalog, String schema,
            String tableName) throws SQLException {
        return Optional.empty();
    }

    /**
     * Alternative to
     * {@link java.sql.DatabaseMetaData#getCrossReference(String, String, String, String, String, String)}.
     */
    default Optional<List<ImportedKey>> getCrossReference(Connection connection, String parentCatalog,
            String parentSchema, String parentTable, String foreignCatalog, String foreignSchema, String foreignTable)
            throws SQLException {
        return Optional.empty();
    }

    /**
     * Per-procedure alternative to
     * {@link java.sql.DatabaseMetaData#getProcedureColumns(String, String, String, String)}.
     */
    default Optional<List<ProcedureColumn>> getProcedureColumns(Connection connection, String catalog, String schema,
            String procedureName) throws SQLException {
        return Optional.empty();
    }

    /**
     * Per-function alternative to
     * {@link java.sql.DatabaseMetaData#getFunctionColumns(String, String, String, String)}.
     */
    default Optional<List<FunctionColumn>> getFunctionColumns(Connection connection, String catalog, String schema,
            String functionName) throws SQLException {
        return Optional.empty();
    }

    /**
     * Per-table alternative to
     * {@link java.sql.DatabaseMetaData#getBestRowIdentifier(String, String, String, int, boolean)}.
     */
    default Optional<List<BestRowIdentifier>> getBestRowIdentifier(Connection connection, String catalog, String schema,
            String tableName, int scope, boolean nullable) throws SQLException {
        return Optional.empty();
    }

    /**
     * Per-table alternative to
     * {@link java.sql.DatabaseMetaData#getVersionColumns(String, String, String)}.
     */
    default Optional<List<VersionColumn>> getVersionColumns(Connection connection, String catalog, String schema,
            String tableName) throws SQLException {
        return Optional.empty();
    }

    /**
     * Bulk alternative to
     * {@link java.sql.DatabaseMetaData#getPseudoColumns(String, String, String, String)}.
     */
    default Optional<List<PseudoColumn>> getAllPseudoColumns(Connection connection, String catalog,
            String schemaPattern, String tableNamePattern, String columnNamePattern) throws SQLException {
        return Optional.empty();
    }

    /**
     * Bulk alternative to
     * {@link java.sql.DatabaseMetaData#getTablePrivileges(String, String, String)}.
     */
    default Optional<List<TablePrivilege>> getAllTablePrivileges(Connection connection, String catalog,
            String schemaPattern, String tableNamePattern) throws SQLException {
        return Optional.empty();
    }

    /**
     * Privileges on non-table objects (schema, database, routine, sequence, ...);
     * no JDBC equivalent exists.
     */
    default Optional<List<ObjectPrivilege>> getAllObjectPrivileges(
            Connection connection, String catalog, String schema) throws SQLException {
        return Optional.empty();
    }

    /**
     * Role membership edges (GRANT role TO grantee); no JDBC equivalent.
     * Empty when the dialect keeps none or the current user may not read them.
     */
    default Optional<List<RoleMembership>> getAllRoleMemberships(
            Connection connection) throws SQLException {
        return Optional.empty();
    }

    /**
     * Database principals (users and roles), built-ins included; no JDBC
     * equivalent. Empty when unreadable for the current user.
     */
    default Optional<List<DatabasePrincipal>> getAllPrincipals(
            Connection connection) throws SQLException {
        return Optional.empty();
    }

    /**
     * Per-table alternative to
     * {@link java.sql.DatabaseMetaData#getColumnPrivileges(String, String, String, String)}.
     */
    default Optional<List<ColumnPrivilege>> getColumnPrivileges(Connection connection, String catalog, String schema,
            String tableName, String columnNamePattern) throws SQLException {
        return Optional.empty();
    }

    /**
     * Bulk alternative to
     * {@link java.sql.DatabaseMetaData#getSuperTypes(String, String, String)}.
     */
    default Optional<List<SuperType>> getAllSuperTypes(Connection connection, String catalog, String schemaPattern,
            String typeNamePattern) throws SQLException {
        return Optional.empty();
    }

    /**
     * Bulk alternative to
     * {@link java.sql.DatabaseMetaData#getSuperTables(String, String, String)}.
     */
    default Optional<List<SuperTable>> getAllSuperTables(Connection connection, String catalog, String schemaPattern,
            String tableNamePattern) throws SQLException {
        return Optional.empty();
    }

    default Optional<List<UserDefinedType>> getAllUDTs(Connection connection, String catalog, String schemaPattern,
            String typeNamePattern, int[] types) throws SQLException {
        List<UserDefinedType> list = getAllUserDefinedTypes(connection, catalog, schemaPattern);
        return list.isEmpty() ? Optional.empty() : Optional.of(list);
    }
}

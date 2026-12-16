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
package org.eclipse.daanse.sql.jdbc.api.meta;

import java.util.List;
import java.util.Set;

import org.eclipse.daanse.sql.jdbc.api.MetadataScope;
import org.eclipse.daanse.sql.model.schema.CatalogReference;
import org.eclipse.daanse.sql.jdbc.api.schema.CheckConstraint;
import org.eclipse.daanse.sql.jdbc.api.schema.ColumnPrivilege;
import org.eclipse.daanse.sql.jdbc.api.schema.DatabasePrincipal;
import org.eclipse.daanse.sql.model.schema.ColumnDefinition;
import org.eclipse.daanse.sql.jdbc.api.schema.Function;
import org.eclipse.daanse.sql.jdbc.api.schema.ImportedKey;
import org.eclipse.daanse.sql.jdbc.api.schema.MaterializedView;
import org.eclipse.daanse.sql.jdbc.api.schema.ObjectPrivilege;
import org.eclipse.daanse.sql.jdbc.api.schema.Partition;
import org.eclipse.daanse.sql.model.schema.PrimaryKey;
import org.eclipse.daanse.sql.jdbc.api.schema.Procedure;
import org.eclipse.daanse.sql.jdbc.api.schema.RoleMembership;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.jdbc.api.schema.Sequence;
import org.eclipse.daanse.sql.jdbc.api.schema.Synonym;
import org.eclipse.daanse.sql.jdbc.api.schema.TableDefinition;
import org.eclipse.daanse.sql.jdbc.api.schema.TablePrivilege;
import org.eclipse.daanse.sql.model.schema.Trigger;
import org.eclipse.daanse.sql.jdbc.api.schema.UniqueConstraint;
import org.eclipse.daanse.sql.jdbc.api.schema.UserDefinedType;
import org.eclipse.daanse.sql.jdbc.api.schema.ViewDefinition;

public interface StructureInfo {
    List<CatalogReference> catalogs();

    List<SchemaReference> schemas();

    List<TableDefinition> tables();

    List<ColumnDefinition> columns();

    /** @return the imported keys (foreign key constraints) */
    List<ImportedKey> importedKeys();

    List<PrimaryKey> primaryKeys();

    /** @return the triggers, empty list if not available */
    default List<Trigger> triggers() {
        return List.of();
    }

    /** @return the sequences, empty list if not available */
    default List<Sequence> sequences() {
        return List.of();
    }

    /** @return the synonyms, empty list if not available */
    default List<Synonym> synonyms() {
        return List.of();
    }

    /** @return the check constraints, empty list if not available */
    default List<CheckConstraint> checkConstraints() {
        return List.of();
    }

    /** @return the unique constraints, empty list if not available */
    default List<UniqueConstraint> uniqueConstraints() {
        return List.of();
    }

    /** @return the user-defined types, empty list if not available */
    default List<UserDefinedType> userDefinedTypes() {
        return List.of();
    }

    /** @return the view definitions, empty list if not available */
    default List<ViewDefinition> viewDefinitions() {
        return List.of();
    }

    /** @return the procedures, empty list if not available */
    default List<Procedure> procedures() {
        return List.of();
    }

    /** @return the functions, empty list if not available */
    default List<Function> functions() {
        return List.of();
    }

    /** @return the materialized views, empty list if not available */
    default List<MaterializedView> materializedViews() {
        return List.of();
    }

    /** @return the partitions, empty list if not available */
    default List<Partition> partitions() {
        return List.of();
    }

    /** @return the table privileges, empty list if not available */
    default List<TablePrivilege> tablePrivileges() {
        return List.of();
    }

    /** @return the column privileges, empty list if not available */
    default List<ColumnPrivilege> columnPrivileges() {
        return List.of();
    }

    /** @return privileges on non-table objects (schema, database, routine, ...), empty list if not available */
    default List<ObjectPrivilege> objectPrivileges() {
        return List.of();
    }

    /** @return role membership edges (GRANT role TO grantee), empty list if not available */
    default List<RoleMembership> roleMemberships() {
        return List.of();
    }

    /** @return database principals (users and roles), empty list if not available */
    default List<DatabasePrincipal> principals() {
        return List.of();
    }

    /**
     * The scope the snapshot was asked for.
     *
     * @return the scope asked for; {@link MetadataScope#USER} where none was, as for a snapshot read
     *         through JDBC alone, which shows what the connected user sees
     */
    default MetadataScope requestedScope() {
        return MetadataScope.USER;
    }

    /**
     * The scope the snapshot was read in: the one asked for, or {@link MetadataScope#USER} where
     * {@link MetadataScope#DATABASE} was asked for and the connection may not read the whole
     * database.
     *
     * @return the scope read in; {@link MetadataScope#USER} where none was asked for
     */
    default MetadataScope scope() {
        return MetadataScope.USER;
    }

    /**
     * The schemas the database keeps for itself, as its metadata provider names them
     * ({@link org.eclipse.daanse.sql.jdbc.api.MetadataProvider#getSystemSchemas}), without those the
     * snapshot did not read. Names a schema as {@link #schemas()} does, in a database without schemas
     * (MySQL, MariaDB) the catalog that stands in for it.
     *
     * @return the system schemas; empty where the snapshot was read without a provider that knows them
     */
    default Set<String> systemSchemas() {
        return Set.of();
    }

}

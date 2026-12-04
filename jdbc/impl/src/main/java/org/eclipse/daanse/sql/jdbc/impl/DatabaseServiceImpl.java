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
package org.eclipse.daanse.sql.jdbc.impl;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.JDBCType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.ToIntFunction;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.jdbc.api.DatabaseService;
import org.eclipse.daanse.sql.jdbc.api.JdbcTypeCodes;
import org.eclipse.daanse.sql.jdbc.api.schema.BestRowIdentifier;
import org.eclipse.daanse.sql.jdbc.api.schema.CheckConstraint;
import org.eclipse.daanse.sql.jdbc.api.schema.ColumnPrivilege;
import org.eclipse.daanse.sql.jdbc.api.schema.PseudoColumn;
import org.eclipse.daanse.sql.jdbc.api.schema.Sequence;
import org.eclipse.daanse.sql.jdbc.api.schema.SuperTable;
import org.eclipse.daanse.sql.jdbc.api.schema.SuperType;
import org.eclipse.daanse.sql.jdbc.api.schema.TablePrivilege;
import org.eclipse.daanse.sql.model.schema.Trigger;
import org.eclipse.daanse.sql.jdbc.api.schema.UniqueConstraint;
import org.eclipse.daanse.sql.jdbc.api.schema.UserDefinedType;
import org.eclipse.daanse.sql.jdbc.api.schema.UserDefinedTypeReference;
import org.eclipse.daanse.sql.jdbc.api.schema.VersionColumn;
import org.eclipse.daanse.sql.jdbc.api.schema.ViewDefinition;
import org.eclipse.daanse.sql.jdbc.api.MetadataProvider;
import org.eclipse.daanse.sql.jdbc.api.MetadataScope;
import org.eclipse.daanse.sql.jdbc.api.MetadataScopeException;
import org.eclipse.daanse.sql.jdbc.api.SchemaFilter;
import org.eclipse.daanse.sql.jdbc.api.meta.DatabaseInfo;
import org.eclipse.daanse.sql.jdbc.api.meta.IdentifierInfo;
import org.eclipse.daanse.sql.jdbc.api.meta.IndexInfo;
import org.eclipse.daanse.sql.jdbc.api.meta.IndexInfoItem;
import org.eclipse.daanse.sql.jdbc.api.meta.MetaInfo;
import org.eclipse.daanse.sql.jdbc.api.meta.StructureInfo;
import org.eclipse.daanse.sql.jdbc.api.meta.TypeInfo;
import org.eclipse.daanse.sql.jdbc.api.meta.TypeInfo.Nullable;
import org.eclipse.daanse.sql.jdbc.api.meta.TypeInfo.Searchable;
import org.eclipse.daanse.sql.model.schema.CatalogReference;
import org.eclipse.daanse.sql.model.schema.ColumnDefinition;
import org.eclipse.daanse.sql.model.schema.ColumnMetaData;
import org.eclipse.daanse.sql.model.schema.ColumnReference;
import org.eclipse.daanse.sql.jdbc.api.schema.Function;
import org.eclipse.daanse.sql.jdbc.api.schema.FunctionColumn;
import org.eclipse.daanse.sql.jdbc.api.schema.FunctionReference;
import org.eclipse.daanse.sql.jdbc.api.schema.ImportedKey;
import org.eclipse.daanse.sql.jdbc.api.schema.MaterializedView;
import org.eclipse.daanse.sql.model.schema.PrimaryKey;
import org.eclipse.daanse.sql.jdbc.api.schema.Procedure;
import org.eclipse.daanse.sql.jdbc.api.schema.ProcedureColumn;
import org.eclipse.daanse.sql.jdbc.api.schema.ProcedureReference;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.jdbc.api.schema.TableDefinition;
import org.eclipse.daanse.sql.jdbc.api.schema.TableMetaData;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.eclipse.daanse.sql.jdbc.record.meta.DatabaseInfoRecord;
import org.eclipse.daanse.sql.jdbc.record.meta.IdentifierInfoRecord;
import org.eclipse.daanse.sql.jdbc.record.meta.MetaInfoRecord;
import org.eclipse.daanse.sql.jdbc.record.meta.StructureInfoRecord;
import org.eclipse.daanse.sql.jdbc.record.meta.TypeInfoRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.BestRowIdentifierRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ColumnDefinitionRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ColumnMetaDataRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ColumnPrivilegeRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.FunctionColumnRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.FunctionRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ImportedKeyRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.IndexInfoItemRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.IndexInfoRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.PrimaryKeyRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ProcedureColumnRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ProcedureRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.PseudoColumnRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.SuperTableRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.SuperTypeRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.TableDefinitionRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.TableMetaDataRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.TablePrivilegeRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.UserDefinedTypeRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.VersionColumnRecord;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ServiceScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Component(service = DatabaseService.class, scope = ServiceScope.SINGLETON)
public class DatabaseServiceImpl implements DatabaseService {

    private static final Logger LOGGER = LoggerFactory.getLogger(DatabaseServiceImpl.class);

    // Index info column positions (from JDBC spec)
    private static final int INDEX_NON_UNIQUE = 4;
    private static final int INDEX_NAME = 6;
    private static final int INDEX_TYPE = 7;
    private static final int INDEX_ORDINAL_POSITION = 8;
    private static final int INDEX_COLUMN_NAME = 9;
    private static final int INDEX_ASC_OR_DESC = 10;
    private static final int INDEX_CARDINALITY = 11;
    private static final int INDEX_PAGES = 12;
    private static final int INDEX_FILTER_CONDITION = 13;

    private static final int[] RESULT_SET_TYPE_VALUES = { ResultSet.TYPE_FORWARD_ONLY,
            ResultSet.TYPE_SCROLL_INSENSITIVE, ResultSet.TYPE_SCROLL_SENSITIVE };

    private static final int[] CONCURRENCY_VALUES = { ResultSet.CONCUR_READ_ONLY, ResultSet.CONCUR_UPDATABLE };

    @Override
    public MetaInfo createMetaInfo(DataSource dataSource) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            return createMetaInfo(connection);
        }
    }

    @Override
    public MetaInfo createMetaInfo(Connection connection) throws SQLException {
        DatabaseMetaData databaseMetaData = connection.getMetaData();
        return readMetaInfo(databaseMetaData);
    }

    @Override
    public MetaInfo createMetaInfo(Connection connection, SchemaFilter schemas) throws SQLException {
        return readMetaInfo(connection.getMetaData(), schemas);
    }

    /**
     * @param dataSource       the data source
     * @param metadataProvider the dialect-specific metadata provider
     * @return MetaInfo snapshot with extended metadata
     * @throws SQLException on database access error
     */
    @Override
    public MetaInfo createMetaInfo(DataSource dataSource, MetadataProvider metadataProvider) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            return createMetaInfo(connection, metadataProvider);
        }
    }

    /**
     * @param connection       the connection (not closed by this method)
     * @param metadataProvider the dialect-specific metadata provider
     * @return MetaInfo snapshot with extended metadata
     * @throws SQLException on database access error
     */
    @Override
    public MetaInfo createMetaInfo(Connection connection, MetadataProvider metadataProvider) throws SQLException {
        return createMetaInfo(connection, metadataProvider, false);
    }

    @Override
    public MetaInfo createMetaInfo(Connection connection, MetadataProvider metadataProvider, boolean strict)
            throws SQLException {
        return createMetaInfo(connection, metadataProvider, strict, SchemaFilter.EVERY_SCHEMA);
    }

    @Override
    public MetaInfo createMetaInfo(Connection connection, MetadataProvider metadataProvider, boolean strict,
            SchemaFilter schemas) throws SQLException {
        DatabaseMetaData databaseMetaData = connection.getMetaData();
        MetadataScope requested = metadataProvider.scope();
        MetadataScope effective = metadataProvider.effectiveScope(connection);
        MetadataProvider provider = metadataProvider;
        if (effective != requested) {
            String product = databaseMetaData.getDatabaseProductName();
            if (strict) {
                throw new MetadataScopeException(product, requested, effective, metadataProvider.scopeRequirement());
            }
            LOGGER.warn("The connection to {} may not read the metadata in scope {}, which needs {}: read in scope {}",
                    product, requested, metadataProvider.scopeRequirement(), effective);
            provider = metadataProvider.withScope(effective);
        }
        return readMetaInfoWithProvider(connection, databaseMetaData, provider, requested, schemas);
    }

    protected MetaInfo readMetaInfoWithProvider(Connection connection, DatabaseMetaData databaseMetaData,
            MetadataProvider provider) throws SQLException {
        return readMetaInfoWithProvider(connection, databaseMetaData, provider, provider.scope());
    }

    /**
     * A snapshot in the scope of {@code provider}, asked for in {@code requested}; the scope is not
     * checked.
     */
    protected MetaInfo readMetaInfoWithProvider(Connection connection, DatabaseMetaData databaseMetaData,
            MetadataProvider provider, MetadataScope requested) throws SQLException {
        return readMetaInfoWithProvider(connection, databaseMetaData, provider, requested,
                SchemaFilter.EVERY_SCHEMA);
    }

    private MetaInfo readMetaInfoWithProvider(Connection connection, DatabaseMetaData databaseMetaData,
            MetadataProvider provider, MetadataScope requested, SchemaFilter filter) throws SQLException {
        Steps steps = new Steps();

        // Standard metadata (always via JDBC)
        DatabaseInfo databaseInfo = readDatabaseInfo(databaseMetaData);
        if (LOGGER.isInfoEnabled()) {
            LOGGER.info("Reading the metadata of {} {}.{} with {} in scope {}, asked for {}",
                    databaseInfo.databaseProductName(), databaseInfo.databaseMajorVersion(),
                    databaseInfo.databaseMinorVersion(), provider.getClass().getSimpleName(), provider.scope(),
                    requested);
        }
        IdentifierInfo identifierInfo = readIdentifierInfo(databaseMetaData);
        steps.begin("type info");
        List<TypeInfo> typeInfos = getTypeInfo(databaseMetaData, provider);
        steps.done(Source.JDBC, typeInfos.size());

        // Catalogs via JDBC; the schemas of the provider's scope where it lists them, else as JDBC
        // lists them.
        steps.begin("catalogs");
        List<CatalogReference> catalogs = getCatalogs(databaseMetaData);
        steps.done(Source.JDBC, catalogs.size());
        steps.begin("schemas");
        Optional<List<SchemaReference>> providerSchemas = provider.getAllSchemas(connection, null);
        List<SchemaReference> listed = providerSchemas.isPresent() ? providerSchemas.get()
                : getSchemas(databaseMetaData);
        // Before anything of a schema is read, the filter decides on it; the schemas it leaves out are
        // read by no step that follows.
        Reach reach = new Reach(filter, systemSchemas(provider, connection), listed, catalogs, databaseMetaData);
        List<SchemaReference> schemas = reach.schemas();
        catalogs = reach.catalogs();
        reach.log(steps, Source.of(providerSchemas));
        List<TableDefinition> tables;
        // A provider's bulk method reads one schema — called without one, the connection's current
        // schema only. So each bulk method is called for every schema of the snapshot, and the
        // snapshot holds the keys, constraints, indexes, … of all its tables, as the per-table JDBC
        // fallbacks do.
        List<String> tableSchemas;
        Optional<List<TableDefinition>> providerTables;
        steps.begin("tables");
        if (providerSchemas.isPresent()) {
            // The schemas of the scope decide, not the driver, which reads as the user does: a
            // provider that reads the tables itself gives them schema by schema.
            List<String> scopeSchemas = schemas.stream().map(SchemaReference::name).distinct().toList();
            providerTables = eachSchemaIfSupported(steps, reach, scopeSchemas,
                    s -> provider.getAllTableDefinitions(connection, null, s, null, null));
            tables = providerTables.isPresent() ? providerTables.get() : jdbcTables(databaseMetaData, reach);
            tables = reach.kept(tables, td -> td.table().schema());
            tableSchemas = union(scopeSchemas, schemaNamesOf(tables));
        } else {
            tables = jdbcTables(databaseMetaData, reach);
            // The tables come from every schema, and the current schema may hold sequences or
            // routines without holding a table.
            tableSchemas = schemaNames(tables, connection, reach);
            // BULK: Tables — a provider that reads the tables itself gives them, schema by schema, as
            // it gives the columns: SQL Server's driver reports no comments, Oracle's only on request.
            providerTables = eachSchemaIfSupported(steps, reach, tableSchemas,
                    s -> provider.getAllTableDefinitions(connection, null, s, null, null));
            if (providerTables.isPresent()) {
                tables = reach.kept(providerTables.get(), td -> td.table().schema());
            }
        }
        steps.done(Source.of(providerTables), tables.size(), tableSchemas.size());
        // BULK: Columns — dialect-optimized when supported (Oracle's ALL_TAB_COLS
        // avoids the COLUMN_DEF LONG quirk that breaks DatabaseMetaData.getColumns).
        steps.begin("columns");
        List<ColumnDefinition> columns;
        Optional<List<ColumnDefinition>> providerColumns = eachSchemaIfSupported(steps, reach, tableSchemas,
                s -> provider.getAllColumnDefinitions(connection, null, s, null, null));
        if (providerColumns.isPresent()) {
            columns = providerColumns.get();
        } else {
            columns = jdbcColumns(databaseMetaData, provider, reach);
        }
        steps.done(Source.of(providerColumns), columns.size(), tableSchemas.size());

        // BULK: Indexes — dialect-optimized or fallback to per-table JDBC
        steps.begin("indexes");
        List<IndexInfo> indexInfos;
        Optional<List<IndexInfo>> providerIndexes = eachSchemaIfSupported(steps, reach, tableSchemas,
                s -> provider.getAllIndexInfo(connection, null, s));
        if (providerIndexes.isPresent()) {
            indexInfos = providerIndexes.get();
        } else {
            indexInfos = getIndexInfo(databaseMetaData, jdbcTables(databaseMetaData, reach), steps);
        }
        steps.done(Source.of(providerIndexes), indexInfos, DatabaseServiceImpl::indexCount, tableSchemas.size());

        // BULK: PrimaryKeys — dialect-optimized or fallback to per-table JDBC
        steps.begin("primary keys");
        List<PrimaryKey> primaryKeys;
        Optional<List<PrimaryKey>> providerPKs = eachSchemaIfSupported(steps, reach, tableSchemas,
                s -> provider.getAllPrimaryKeys(connection, null, s));
        if (providerPKs.isPresent()) {
            primaryKeys = providerPKs.get();
        } else {
            primaryKeys = new ArrayList<>();
            for (TableDefinition tableDefinition : tables) {
                steps.table(tableDefinition.table(), tables.size());
                PrimaryKey pk = getPrimaryKey(databaseMetaData, tableDefinition.table());
                if (pk != null) {
                    primaryKeys.add(pk);
                }
            }
        }
        steps.done(Source.of(providerPKs), primaryKeys.size(), tableSchemas.size());

        // BULK: ImportedKeys — dialect-optimized or fallback to per-table JDBC
        steps.begin("foreign key columns");
        List<ImportedKey> importedKeys;
        Optional<List<ImportedKey>> providerFKs = eachSchemaIfSupported(steps, reach, tableSchemas,
                s -> provider.getAllImportedKeys(connection, null, s));
        if (providerFKs.isPresent()) {
            importedKeys = providerFKs.get();
        } else {
            importedKeys = new ArrayList<>();
            for (TableDefinition tableDefinition : tables) {
                steps.table(tableDefinition.table(), tables.size());
                importedKeys.addAll(getImportedKeys(databaseMetaData, tableDefinition.table()));
            }
        }
        steps.done(Source.of(providerFKs), importedKeys.size(), tableSchemas.size());

        // NEW metadata — only via dialect, no JDBC fallback needed
        // Sequences, user-defined types and routines may lie in a schema that holds no table: they are
        // read for every schema the database reports as well.
        List<String> everySchema = everySchema(tableSchemas, reach);
        steps.begin("triggers");
        List<Trigger> triggers =
                eachSchema(steps, reach, tableSchemas, s -> provider.getAllTriggers(connection, null, s));
        steps.done(Source.PROVIDER, triggers.size(), tableSchemas.size());
        steps.begin("sequences");
        List<Sequence> sequences =
                eachSchema(steps, reach, everySchema, s -> provider.getAllSequences(connection, null, s));
        steps.done(Source.PROVIDER, sequences.size(), everySchema.size());
        steps.begin("synonyms");
        List<org.eclipse.daanse.sql.jdbc.api.schema.Synonym> synonyms =
                eachSchema(steps, reach, tableSchemas, s -> provider.getAllSynonyms(connection, null, s));
        steps.done(Source.PROVIDER, synonyms.size(), tableSchemas.size());
        steps.begin("check constraints");
        List<CheckConstraint> checkConstraints =
                eachSchema(steps, reach, tableSchemas, s -> provider.getAllCheckConstraints(connection, null, s));
        steps.done(Source.PROVIDER, checkConstraints.size(), tableSchemas.size());
        steps.begin("unique constraints");
        List<UniqueConstraint> uniqueConstraints =
                eachSchema(steps, reach, tableSchemas, s -> provider.getAllUniqueConstraints(connection, null, s));
        steps.done(Source.PROVIDER, uniqueConstraints.size(), tableSchemas.size());
        steps.begin("user-defined types");
        List<UserDefinedType> userDefinedTypes =
                eachSchema(steps, reach, everySchema, s -> provider.getAllUserDefinedTypes(connection, null, s));
        steps.done(Source.PROVIDER, userDefinedTypes.size(), everySchema.size());
        steps.begin("view definitions");
        List<ViewDefinition> viewDefinitions =
                eachSchema(steps, reach, tableSchemas, s -> provider.getAllViewDefinitions(connection, null, s));
        steps.done(Source.PROVIDER, viewDefinitions.size(), tableSchemas.size());
        steps.begin("procedures");
        List<Procedure> procedures =
                eachSchema(steps, reach, everySchema, s -> provider.getAllProcedures(connection, null, s));
        steps.done(Source.PROVIDER, procedures.size(), everySchema.size());
        steps.begin("functions");
        List<Function> functions =
                eachSchema(steps, reach, everySchema, s -> provider.getAllFunctions(connection, null, s));
        steps.done(Source.PROVIDER, functions.size(), everySchema.size());
        steps.begin("materialized views");
        List<MaterializedView> materializedViews =
                eachSchema(steps, reach, tableSchemas, s -> provider.getAllMaterializedViews(connection, null, s));
        steps.done(Source.PROVIDER, materializedViews.size(), tableSchemas.size());
        steps.begin("partitions");
        List<org.eclipse.daanse.sql.jdbc.api.schema.Partition> partitions =
                eachSchema(steps, reach, tableSchemas, s -> provider.getAllPartitions(connection, null, s));
        steps.done(Source.PROVIDER, partitions.size(), tableSchemas.size());

        // Deduplicate materialized views out of tables() and viewDefinitions(): Oracle's
        // JDBC driver reports MVs as TABLE_TYPE='TABLE', PostgreSQL's as
        // TABLE_TYPE='MATERIALIZED VIEW'. Either way, when a provider returns them in
        // getAllMaterializedViews we keep them only there.
        if (!materializedViews.isEmpty()) {
            Set<String> mvKeys = new HashSet<>();
            for (MaterializedView mv : materializedViews) {
                mvKeys.add(tableKey(mv.view()));
            }
            List<TableDefinition> filteredTables = new ArrayList<>(tables.size());
            for (TableDefinition td : tables) {
                if (!mvKeys.contains(tableKey(td.table()))) {
                    filteredTables.add(td);
                }
            }
            tables = filteredTables;
            List<ViewDefinition> filteredViews = new ArrayList<>(viewDefinitions.size());
            for (ViewDefinition vd : viewDefinitions) {
                if (!mvKeys.contains(tableKey(vd.view()))) {
                    filteredViews.add(vd);
                }
            }
            viewDefinitions = filteredViews;
        }

        // Privileges — only via dialect providers; the plain-JDBC path stays without them.
        steps.begin("table privileges");
        Optional<List<org.eclipse.daanse.sql.jdbc.api.schema.TablePrivilege>> providerTablePrivileges =
                eachSchemaIfSupported(steps, reach, tableSchemas,
                        s -> provider.getAllTablePrivileges(connection, null, s, null));
        List<org.eclipse.daanse.sql.jdbc.api.schema.TablePrivilege> tablePrivileges =
                providerTablePrivileges.orElse(List.of());
        steps.done(Source.ofProviderAlone(providerTablePrivileges), tablePrivileges.size(), tableSchemas.size());
        steps.begin("column privileges");
        List<org.eclipse.daanse.sql.jdbc.api.schema.ColumnPrivilege> columnPrivileges = new ArrayList<>();
        // A provider that reads column privileges and fails for a table says so at DEBUG; one that
        // does not read them gives none for every table.
        boolean byProvider = false;
        int unread = 0;
        for (TableDefinition td : tables) {
            String tpSchema = td.table().schema().map(SchemaReference::name).orElse(null);
            steps.table(td.table(), tables.size());
            Optional<List<org.eclipse.daanse.sql.jdbc.api.schema.ColumnPrivilege>> ofTable =
                    provider.getColumnPrivileges(connection, null, tpSchema, td.table().name(), null);
            if (ofTable.isPresent()) {
                byProvider = true;
                columnPrivileges.addAll(ofTable.get());
            } else if (LOGGER.isWarnEnabled()) {
                unread++;
            }
        }
        if (byProvider && unread > 0) {
            LOGGER.warn("column privileges: {} of {} tables not read, the snapshot lacks their column privileges",
                    unread, tables.size());
        }
        steps.done(byProvider || tables.isEmpty() ? Source.PROVIDER : Source.NONE, columnPrivileges.size(),
                tableSchemas.size());

        steps.begin("routine privileges");
        Optional<List<org.eclipse.daanse.sql.jdbc.api.schema.ObjectPrivilege>> providerObjectPrivileges =
                eachSchemaIfSupported(steps, reach, tableSchemas,
                        s -> provider.getAllObjectPrivileges(connection, null, s));
        List<org.eclipse.daanse.sql.jdbc.api.schema.ObjectPrivilege> objectPrivileges =
                providerObjectPrivileges.orElse(List.of());
        steps.done(Source.ofProviderAlone(providerObjectPrivileges), objectPrivileges.size(), tableSchemas.size());

        steps.begin("role memberships");
        Optional<List<org.eclipse.daanse.sql.jdbc.api.schema.RoleMembership>> providerMemberships =
                provider.getAllRoleMemberships(connection);
        List<org.eclipse.daanse.sql.jdbc.api.schema.RoleMembership> roleMemberships =
                providerMemberships.orElse(List.of());
        steps.done(Source.ofProviderAlone(providerMemberships), roleMemberships.size());

        steps.begin("users and roles");
        Optional<List<org.eclipse.daanse.sql.jdbc.api.schema.DatabasePrincipal>> providerPrincipals =
                provider.getAllPrincipals(connection);
        List<org.eclipse.daanse.sql.jdbc.api.schema.DatabasePrincipal> principals =
                providerPrincipals.orElse(List.of());
        steps.done(Source.ofProviderAlone(providerPrincipals), principals.size());

        // What a provider reads for a kept schema may lie in another one, as Oracle gives a PUBLIC
        // synonym with the schema it points into: the snapshot holds nothing of a schema left out.
        StructureInfo structureInfo = new StructureInfoRecord(catalogs, schemas, tables,
                reach.kept(columns, c -> c.column().table().flatMap(TableReference::schema)),
                reach.kept(importedKeys, k -> k.foreignKeyColumn().table().flatMap(TableReference::schema)),
                reach.kept(primaryKeys, pk -> pk.table().schema()), reach.kept(triggers, t -> t.table().schema()),
                reach.kept(sequences, q -> q.reference().schema()),
                reach.kept(checkConstraints, c -> c.table().schema()),
                reach.kept(uniqueConstraints, c -> c.table().schema()),
                reach.kept(userDefinedTypes, t -> t.reference().schema()),
                reach.kept(viewDefinitions, v -> v.view().schema()),
                reach.kept(procedures, p -> p.reference().schema()),
                reach.kept(functions, f -> f.reference().schema()),
                reach.kept(materializedViews, v -> v.view().schema()), reach.kept(partitions, p -> p.table().schema()),
                reach.kept(tablePrivileges, p -> p.table().schema()),
                reach.kept(columnPrivileges, p -> p.column().table().flatMap(TableReference::schema)),
                reach.keptByName(objectPrivileges, p -> p.schemaName()), roleMemberships, principals,
                reach.kept(synonyms, y -> y.reference().schema()), requested, provider.scope(),
                reach.systemSchemas());
        // The schemas each step went through: a database whose schemas are its catalogs lists none.
        if (LOGGER.isInfoEnabled()) {
            LOGGER.info("Read {} in {} steps: {} schemas, {} tables and views, {} columns, {} routines",
                    databaseInfo.databaseProductName(), steps.count(), tableSchemas.size(),
                    tables.size() + materializedViews.size(), columns.size(), procedures.size() + functions.size());
        }
        return new MetaInfoRecord(databaseInfo, structureInfo, identifierInfo, typeInfos,
                reach.kept(indexInfos, i -> i.tableReference().schema()));
    }

    /**
     * The schemas the database keeps for itself, as {@code provider} knows them; none where it cannot
     * tell, so that the snapshot is read without them.
     */
    private static Set<String> systemSchemas(MetadataProvider provider, Connection connection) {
        try {
            return provider.getSystemSchemas(connection);
        } catch (SQLException e) {
            LOGGER.warn("schemas: which the database keeps for itself is not read, none counts as one: {} "
                    + "(SQLState {})", e.getMessage(), e.getSQLState());
            return Set.of();
        }
    }

    /** The names of the schemas the tables lie in, as {@link #schemaNames} names them. */
    private static List<String> schemaNamesOf(List<TableDefinition> tables) {
        Set<String> names = new LinkedHashSet<>();
        for (TableDefinition td : tables) {
            td.table().schema().map(SchemaReference::name).ifPresent(names::add);
        }
        return List.copyOf(names);
    }

    /** {@code first}, then what {@code second} adds, each once. */
    private static List<String> union(List<String> first, List<String> second) {
        Set<String> names = new LinkedHashSet<>(first);
        names.addAll(second);
        return List.copyOf(names);
    }

    /**
     * The schemas the tables lie in, and every other schema the database reports, named as the
     * providers name a schema: for a database without schemas (MySQL, MariaDB), its catalogs, which
     * {@link #namespaceOf} takes as the schemas.
     */
    private static List<String> everySchema(List<String> tableSchemas, Reach reach) {
        Set<String> names = new LinkedHashSet<>(tableSchemas);
        if (reach.catalogsStandIn()) {
            reach.catalogs().forEach(catalog -> names.add(catalog.name()));
        } else {
            reach.schemas().forEach(schema -> names.add(schema.name()));
        }
        return List.copyOf(names);
    }

    /** Reads the bulk metadata of one schema. */
    @FunctionalInterface
    private interface SchemaRead<T> {
        T read(String schema) throws SQLException;
    }

    /**
     * The schemas the tables lie in, as the providers name a schema: the schema, or for a database
     * without schemas (MySQL, MariaDB) the catalog, which {@link #namespaceOf} takes as the schema.
     * Then the connection's current schema, named the same way, which a provider reads when it is
     * given none: it may hold sequences or routines without holding a table.
     */
    private static List<String> schemaNames(List<TableDefinition> tables, Connection connection, Reach reach)
            throws SQLException {
        Set<String> names = new LinkedHashSet<>(schemaNamesOf(tables));
        String current = connection.getSchema() != null ? connection.getSchema() : connection.getCatalog();
        if (current != null && reach.keeps(current)) {
            names.add(current);
        }
        return List.copyOf(names);
    }

    /**
     * {@code read} for every schema {@code reach} keeps, the results one after another, each once:
     * the reads of two schemas can overlap, as Oracle reports a PUBLIC synonym with the schema it
     * points into and with PUBLIC. Without schemas, once without one, unless {@code reach} left
     * schemas out: read without a schema, a provider reads the connection's current one, which is
     * then one of them.
     * Each schema is logged at DEBUG as a part of the step {@code steps} reads.
     */
    private static <T> List<T> eachSchema(Steps steps, Reach reach, List<String> schemas, SchemaRead<List<T>> read)
            throws SQLException {
        if (schemas.isEmpty()) {
            return reach.leftOutAny() ? List.of() : read.read(null);
        }
        Set<T> all = new LinkedHashSet<>();
        for (String schema : schemas) {
            if (!reach.keeps(schema)) {
                continue;
            }
            List<T> part = read.read(schema);
            LOGGER.debug("{}: {} in schema {}", steps.step(), part.size(), schema);
            all.addAll(part);
        }
        return List.copyOf(all);
    }

    /**
     * As {@link #eachSchema}, for the bulk methods a provider may not support: empty when it does
     * not, so the caller falls back to plain JDBC.
     */
    private static <T> Optional<List<T>> eachSchemaIfSupported(Steps steps, Reach reach, List<String> schemas,
            SchemaRead<Optional<List<T>>> read) throws SQLException {
        if (schemas.isEmpty()) {
            return reach.leftOutAny() ? Optional.of(List.of()) : read.read(null);
        }
        Set<T> all = new LinkedHashSet<>();
        for (String schema : schemas) {
            if (!reach.keeps(schema)) {
                continue;
            }
            Optional<List<T>> part = read.read(schema);
            if (part.isEmpty()) {
                LOGGER.debug("{}: not read by the provider", steps.step());
                return Optional.empty();
            }
            LOGGER.debug("{}: {} in schema {}", steps.step(), part.get().size(), schema);
            all.addAll(part.get());
        }
        return Optional.of(List.copyOf(all));
    }

    /** The indexes of {@code indexInfos}, each named one of a table once. */
    private static int indexCount(List<IndexInfo> indexInfos) {
        int count = 0;
        for (IndexInfo indexInfo : indexInfos) {
            count += (int) indexInfo.indexInfoItems().stream().map(IndexInfoItem::indexName)
                    .flatMap(Optional::stream).distinct().count();
        }
        return count;
    }

    /** Where a step read: the provider's own queries, the JDBC metadata, or neither. */
    private enum Source {

        PROVIDER("provider"), JDBC("jdbc"), NONE("not read");

        private final String label;

        Source(String label) {
            this.label = label;
        }

        /** The provider where it read, else the JDBC metadata. */
        static Source of(Optional<?> byProvider) {
            return byProvider.isPresent() ? PROVIDER : JDBC;
        }

        /** The provider where it read; nothing else reads this. */
        static Source ofProviderAlone(Optional<?> byProvider) {
            return byProvider.isPresent() ? PROVIDER : NONE;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /**
     * The log of one reading. A step is named before it reads, and logged at INFO when it is done:
     * what it read and where. Where it asks table by table, each table is logged at DEBUG, and every
     * {@value #PROGRESS} tables the progress at INFO, so that a long step does not look like a hang.
     */
    private static final class Steps {

        private static final int PROGRESS = 1000;

        private final boolean info = LOGGER.isInfoEnabled();
        private String step;
        private int count;
        private int tables;

        /** {@code step} reads from now on. */
        void begin(String step) {
            this.step = step;
            count++;
            tables = 0;
        }

        String step() {
            return step;
        }

        void done(Source source, int read) {
            LOGGER.info("{}: {} ({})", step, read, source);
        }

        void done(Source source, int read, int schemas) {
            LOGGER.info("{}: {} in {} schemas ({})", step, read, schemas, source);
        }

        /** Done, keeping {@code kept} of the {@code of} it read. */
        void kept(Source source, int kept, int of) {
            LOGGER.info("{}: {} of {} ({})", step, kept, of, source);
        }

        /** As {@link #done(Source, int, int)}, what was read counted by {@code count}. */
        <T> void done(Source source, List<T> read, ToIntFunction<List<T>> count, int schemas) {
            if (info) {
                done(source, count.applyAsInt(read), schemas);
            }
        }

        /** The step reads {@code table} next, of {@code of} tables it reads one by one. */
        void table(TableReference table, int of) {
            tables++;
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("{}: table {}.{}, {} of {}", step, table.schema().map(SchemaReference::name).orElse(null),
                        table.name(), tables, of);
            }
            if (info && tables % PROGRESS == 0) {
                LOGGER.info("{}: {} of {} tables", step, tables, of);
            }
        }

        int count() {
            return count;
        }
    }

    /**
     * The schemas one reading reaches: those of the schemas the database lists that the filter keeps,
     * by the name the snapshot gives them, and those it keeps of the schemas the database keeps for
     * itself without listing them. Where the database lists no schemas, its catalogs stand in for
     * them, as {@link #namespaceOf} takes a catalog for the schema (MySQL, MariaDB). The filter is
     * asked once a name; a table without a schema is always kept.
     */
    private static final class Reach {

        private final SchemaFilter filter;
        private final boolean every;
        private final Set<String> system;
        private final Map<String, Boolean> verdicts = new HashMap<>();
        private final List<SchemaReference> schemas;
        private final List<CatalogReference> catalogs;
        private final List<String> leftOut = new ArrayList<>();
        private final List<String> unlistedLeftOut = new ArrayList<>();
        private final boolean catalogsStandIn;
        private final int listed;
        /** One JDBC call for each kept schema or catalog; {@code null} where one call for all reads no more. */
        private final List<Place> places;

        Reach(SchemaFilter filter, Set<String> system, List<SchemaReference> listedSchemas,
                List<CatalogReference> listedCatalogs, DatabaseMetaData databaseMetaData) throws SQLException {
            this.filter = filter;
            this.every = filter == SchemaFilter.EVERY_SCHEMA;
            this.system = system;
            this.catalogsStandIn = listedSchemas.isEmpty();
            if (every) {
                schemas = listedSchemas;
                catalogs = listedCatalogs;
                listed = listedSchemas.size();
                places = null;
                return;
            }
            Set<String> kept = new LinkedHashSet<>();
            Set<String> names = new HashSet<>();
            if (!listedSchemas.isEmpty()) {
                schemas = listedSchemas.stream().filter(s -> judge(s.name(), kept)).toList();
                catalogs = listedCatalogs;
                listed = listedSchemas.size();
                listedSchemas.forEach(s -> names.add(s.name()));
            } else {
                schemas = listedSchemas;
                catalogs = listedCatalogs.stream().filter(c -> judge(c.name(), kept)).toList();
                listed = listedCatalogs.size();
                listedCatalogs.forEach(c -> names.add(c.name()));
            }
            // Some schemas the database keeps for itself it does not list (PostgreSQL's pg_toast, the
            // temporary schemas of other sessions); a reading of all schemas reaches their tables, so
            // a reading schema by schema reads those of them the filter keeps.
            for (String name : system) {
                if (names.contains(name)) {
                    continue;
                }
                if (keeps(name)) {
                    kept.add(name);
                } else {
                    unlistedLeftOut.add(name);
                }
            }
            if (leftOut.isEmpty() && unlistedLeftOut.isEmpty()) {
                places = null;
                return;
            }
            String escape = databaseMetaData.getSearchStringEscape();
            List<Place> each = new ArrayList<>();
            for (String name : kept) {
                each.add(listedSchemas.isEmpty() ? new Place(name, null, name)
                        : new Place(null, pattern(name, escape), name));
            }
            places = List.copyOf(each);
        }

        private boolean judge(String name, Set<String> kept) {
            if (keeps(name)) {
                kept.add(name);
                return true;
            }
            if (!leftOut.contains(name)) {
                leftOut.add(name);
            }
            return false;
        }

        boolean keeps(String name) {
            return every || name == null || verdicts.computeIfAbsent(name, n -> filter.reads(n, system.contains(n)));
        }

        boolean keeps(Optional<SchemaReference> schema) {
            return schema.isEmpty() || keeps(schema.get().name());
        }

        /** Whether the database lists no schemas, so that its catalogs stand in for them. */
        boolean catalogsStandIn() {
            return catalogsStandIn;
        }

        /** Whether the filter left out a schema the database lists. */
        boolean leftOutAny() {
            return !leftOut.isEmpty();
        }

        List<SchemaReference> schemas() {
            return schemas;
        }

        List<CatalogReference> catalogs() {
            return catalogs;
        }

        List<Place> places() {
            return places;
        }

        /** Those of {@code read} in a kept schema or in none; the schema of each as {@code schemaOf} gives it. */
        <T> List<T> kept(List<T> read, java.util.function.Function<T, Optional<SchemaReference>> schemaOf) {
            if (every) {
                return read;
            }
            return read.stream().filter(t -> keeps(schemaOf.apply(t))).toList();
        }

        /** As {@link #kept}, the schema of each named by {@code schemaOf}. */
        <T> List<T> keptByName(List<T> read, java.util.function.Function<T, Optional<String>> schemaOf) {
            if (every) {
                return read;
            }
            return read.stream().filter(t -> schemaOf.apply(t).map(this::keeps).orElse(true)).toList();
        }

        /** The system schemas, without those left out. */
        Set<String> systemSchemas() {
            if (every) {
                return Set.copyOf(system);
            }
            Set<String> kept = new LinkedHashSet<>();
            system.stream().filter(this::keeps).forEach(kept::add);
            return Set.copyOf(kept);
        }

        /**
         * Logs the step of the schemas: with a filter how many it kept of those listed, which are the
         * catalogs where they stand in for the schemas, and the names left out at DEBUG.
         */
        void log(Steps steps, Source source) {
            LOGGER.debug("schemas: kept by the database for itself {}", system);
            if (every) {
                steps.done(source, listed);
                return;
            }
            steps.kept(source, listed - leftOut.size(), listed);
            LOGGER.debug("schemas: not read {}, nor of those the database does not list {}", leftOut,
                    unlistedLeftOut);
        }

        /**
         * {@code name} as a JDBC search pattern that matches it alone: {@code _} and {@code %} escaped.
         * A driver without an escape gets the name as it is; the rows of other schemas it then
         * matches are dropped by name.
         */
        private static String pattern(String name, String escape) {
            if (escape == null || escape.isEmpty()) {
                return name;
            }
            StringBuilder pattern = new StringBuilder(name.length() + 4);
            for (int i = 0; i < name.length(); i++) {
                char c = name.charAt(i);
                if (c == '_' || c == '%' || name.startsWith(escape, i)) {
                    pattern.append(escape);
                }
                pattern.append(c);
            }
            return pattern.toString();
        }
    }

    /**
     * One JDBC metadata call of a kept schema: the catalog and the schema pattern to ask with, and the
     * name its rows must carry.
     */
    private record Place(String catalog, String schemaPattern, String name) {

        boolean holds(Optional<SchemaReference> schema) {
            return schema.map(s -> name.equals(s.name())).orElse(false);
        }
    }

    /** The tables of the schemas {@code reach} reads, as JDBC reports them. */
    private List<TableDefinition> jdbcTables(DatabaseMetaData databaseMetaData, Reach reach) throws SQLException {
        if (reach.places() == null) {
            return reach.kept(getTableDefinitions(databaseMetaData), td -> td.table().schema());
        }
        List<TableDefinition> tables = new ArrayList<>();
        for (Place place : reach.places()) {
            for (TableDefinition td : getTableDefinitions(databaseMetaData, place.catalog(), place.schemaPattern(),
                    null, null)) {
                if (place.holds(td.table().schema())) {
                    tables.add(td);
                }
            }
        }
        return List.copyOf(tables);
    }

    /**
     * The columns of the schemas {@code reach} reads, as JDBC reports them, their type codes read with
     * the codes {@code provider} knows.
     */
    private List<ColumnDefinition> jdbcColumns(DatabaseMetaData databaseMetaData, MetadataProvider provider,
            Reach reach) throws SQLException {
        if (reach.places() == null) {
            return reach.kept(getColumnDefinitions(databaseMetaData, provider),
                    c -> c.column().table().flatMap(TableReference::schema));
        }
        List<ColumnDefinition> columns = new ArrayList<>();
        for (Place place : reach.places()) {
            for (ColumnDefinition column : getColumnDefinitions(databaseMetaData, provider, place.catalog(),
                    place.schemaPattern(), null, null)) {
                if (place.holds(column.column().table().flatMap(TableReference::schema))) {
                    columns.add(column);
                }
            }
        }
        return List.copyOf(columns);
    }

    private static String tableKey(TableReference table) {
        String schema = table.schema().map(SchemaReference::name).orElse("");
        String catalog = table.schema().flatMap(SchemaReference::catalog).map(CatalogReference::name).orElse("");
        return catalog + "\u0001" + schema + "\u0001" + table.name();
    }

    protected MetaInfo readMetaInfo(DatabaseMetaData databaseMetaData) throws SQLException {
        return readMetaInfo(databaseMetaData, SchemaFilter.EVERY_SCHEMA);
    }

    private MetaInfo readMetaInfo(DatabaseMetaData databaseMetaData, SchemaFilter filter) throws SQLException {
        Steps steps = new Steps();
        DatabaseInfo databaseInfo = readDatabaseInfo(databaseMetaData);
        LOGGER.info("Reading the metadata of {} {}.{} through JDBC alone, in scope USER",
                databaseInfo.databaseProductName(), databaseInfo.databaseMajorVersion(),
                databaseInfo.databaseMinorVersion());
        IdentifierInfo identifierInfo = readIdentifierInfo(databaseMetaData);
        steps.begin("type info");
        List<TypeInfo> typeInfos = getTypeInfo(databaseMetaData, MetadataProvider.EMPTY);
        steps.done(Source.JDBC, typeInfos.size());
        Reach reach = jdbcReach(databaseMetaData, filter, steps);
        StructureInfo structureInfo = getStructureInfo(databaseMetaData, reach, steps);
        steps.begin("indexes");
        List<IndexInfo> indexInfos = getIndexInfo(databaseMetaData, jdbcTables(databaseMetaData, reach), steps);
        steps.done(Source.JDBC, indexInfos, DatabaseServiceImpl::indexCount, structureInfo.schemas().size());
        if (LOGGER.isInfoEnabled()) {
            LOGGER.info("Read {} in {} steps: {} schemas, {} tables and views, {} columns",
                    databaseInfo.databaseProductName(), steps.count(), structureInfo.schemas().size(),
                    structureInfo.tables().size(), structureInfo.columns().size());
        }
        return new MetaInfoRecord(databaseInfo, structureInfo, identifierInfo, typeInfos, indexInfos);
    }

    public List<IndexInfo> getIndexInfo(DatabaseMetaData databaseMetaData) throws SQLException {
        Steps steps = new Steps();
        steps.begin("indexes");
        return getIndexInfo(databaseMetaData, getTableDefinitions(databaseMetaData), steps);
    }

    /** The indexes of {@code tables}, asked table by table. */
    private List<IndexInfo> getIndexInfo(DatabaseMetaData databaseMetaData, List<TableDefinition> tables, Steps steps)
            throws SQLException {
        List<IndexInfo> indexInfos = new ArrayList<>();
        int unread = 0;
        SQLException first = null;
        for (TableDefinition tableDefinition : tables) {
            steps.table(tableDefinition.table(), tables.size());
            String catalog = null;
            String schema = null;
            TableReference table = tableDefinition.table();
            List<IndexInfoItem> indexInfoItems = new ArrayList<>();
            Optional<SchemaReference> oSchema = table.schema();
            if (oSchema.isPresent()) {
                SchemaReference sr = oSchema.get();
                schema = oSchema.get().name();
                if (sr.catalog().isPresent()) {
                    catalog = sr.catalog().get().name();
                }
            }
            try (ResultSet resultSet = databaseMetaData.getIndexInfo(catalog, schema, table.name(), false, true)) {
                while (resultSet.next()) {
                    boolean nonUnique = resultSet.getBoolean(INDEX_NON_UNIQUE);
                    Optional<String> indexName = Optional.ofNullable(resultSet.getString(INDEX_NAME));
                    int type = resultSet.getInt(INDEX_TYPE);
                    int ordinalPosition = resultSet.getInt(INDEX_ORDINAL_POSITION);
                    String columnNameStr = resultSet.getString(INDEX_COLUMN_NAME);
                    Optional<ColumnReference> colRef = Optional.ofNullable(columnNameStr)
                            .map(cn -> new ColumnReference(Optional.of(table), cn));
                    String ascOrDesc = resultSet.getString(INDEX_ASC_OR_DESC);
                    Optional<Boolean> ascending = ascOrDesc == null ? Optional.empty() :
                            Optional.of("A".equalsIgnoreCase(ascOrDesc));
                    long cardinality = resultSet.getLong(INDEX_CARDINALITY);
                    long pages = resultSet.getLong(INDEX_PAGES);
                    Optional<String> filterCondition = Optional.ofNullable(resultSet.getString(INDEX_FILTER_CONDITION));

                    IndexInfoItem.IndexType indexType = IndexInfoItem.IndexType.of(type);
                    indexInfoItems.add(new IndexInfoItemRecord(indexName, indexType, colRef, ordinalPosition,
                            ascending, cardinality, pages, filterCondition, !nonUnique));
                }
            } catch (SQLException e) {
                if (LOGGER.isWarnEnabled()) {
                    unread++;
                    if (first == null) {
                        first = e;
                    }
                }
                LOGGER.debug("indexes: {}.{}.{} not read: {} (SQLState {})", catalog, schema, table.name(),
                        e.getMessage(), e.getSQLState());

                continue;
            }
            indexInfos.add(new IndexInfoRecord(table, indexInfoItems));
        }
        if (first != null) {
            LOGGER.warn("indexes: {} of {} tables not read, the snapshot lacks their indexes: {} (SQLState {})", unread,
                    tables.size(), first.getMessage(), first.getSQLState());
        }
        return List.copyOf(indexInfos);
    }

    protected StructureInfo getStructureInfo(DatabaseMetaData databaseMetaData) throws SQLException {
        Steps steps = new Steps();
        return getStructureInfo(databaseMetaData, jdbcReach(databaseMetaData, SchemaFilter.EVERY_SCHEMA, steps),
                steps);
    }

    /**
     * Lists the catalogs and schemas through JDBC and lets {@code filter} decide which are read.
     * Without a provider no schema counts as one the database keeps for itself.
     */
    private Reach jdbcReach(DatabaseMetaData databaseMetaData, SchemaFilter filter, Steps steps) throws SQLException {
        steps.begin("catalogs");
        List<CatalogReference> catalogs = getCatalogs(databaseMetaData);
        steps.done(Source.JDBC, catalogs.size());
        steps.begin("schemas");
        Reach reach = new Reach(filter, Set.of(), getSchemas(databaseMetaData), catalogs, databaseMetaData);
        reach.log(steps, Source.JDBC);
        return reach;
    }

    /** The structure of the catalogs and schemas {@code reach} reaches, through JDBC alone. */
    private StructureInfo getStructureInfo(DatabaseMetaData databaseMetaData, Reach reach, Steps steps)
            throws SQLException {
        List<CatalogReference> catalogs = reach.catalogs();
        List<SchemaReference> schemas = reach.schemas();
        steps.begin("tables");
        List<TableDefinition> tables = jdbcTables(databaseMetaData, reach);
        steps.done(Source.JDBC, tables.size());
        steps.begin("columns");
        List<ColumnDefinition> columns = jdbcColumns(databaseMetaData, MetadataProvider.EMPTY, reach);
        steps.done(Source.JDBC, columns.size());

        steps.begin("primary keys and foreign key columns");
        List<ImportedKey> importedKeys = new ArrayList<ImportedKey>();
        List<PrimaryKey> primaryKeys = new ArrayList<PrimaryKey>();
        for (TableDefinition tableDefinition : tables) {
            steps.table(tableDefinition.table(), tables.size());
            List<ImportedKey> iks = getImportedKeys(databaseMetaData, tableDefinition.table());
            importedKeys.addAll(iks);

            PrimaryKey pk = getPrimaryKey(databaseMetaData, tableDefinition.table());
            if (pk != null) {
                primaryKeys.add(pk);
            }
        }
        if (LOGGER.isInfoEnabled()) {
            steps.done(Source.JDBC, primaryKeys.size() + importedKeys.size());
        }

        // JDBC shows what the connected user sees, and nothing else was asked for
        return new StructureInfoRecord(catalogs, schemas, tables, columns, importedKeys, primaryKeys, List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), MetadataScope.USER,
                MetadataScope.USER);
    }

    /**
     * The namespace a relation lives in. A driver that reports no schema keeps
     * it in the catalog - MySQL and MariaDB call it a database - so the catalog
     * name stands in. Without that a consumer grouping relations by schema
     * loses every one of them on those servers.
     */
    private static Optional<SchemaReference> namespaceOf(Optional<String> catalogName, Optional<String> schemaName) {
        Optional<CatalogReference> catalog = catalogName.map(CatalogReference::new);
        return schemaName.map(sn -> new SchemaReference(catalog, sn))
                .or(() -> catalogName.map(cn -> new SchemaReference(Optional.empty(), cn)));
    }

    private List<CatalogReference> getCatalogs(DatabaseMetaData databaseMetaData) throws SQLException {

        List<CatalogReference> catalogs = new ArrayList<>();
        try (ResultSet rs = databaseMetaData.getCatalogs()) {
            while (rs.next()) {
                final String catalogName = rs.getString("TABLE_CAT");
                catalogs.add(new CatalogReference(catalogName));
            }
        }
        return List.copyOf(catalogs);
    }

    private List<SchemaReference> getSchemas(DatabaseMetaData databaseMetaData) throws SQLException {
        return getSchemas(databaseMetaData, null);
    }

    private List<SchemaReference> getSchemas(DatabaseMetaData databaseMetaData, CatalogReference catalog)
            throws SQLException {

        String catalogName = null;

        if (catalog != null) {
            catalogName = catalog.name();
        }

        List<SchemaReference> schemas = new ArrayList<>();
        try (ResultSet rs = databaseMetaData.getSchemas(catalogName, null)) {
            while (rs.next()) {
                final String schemaName = rs.getString("TABLE_SCHEM");
                final Optional<CatalogReference> c = Optional.ofNullable(rs.getString("TABLE_CATALOG"))
                        .map(cat -> new CatalogReference(cat));
                schemas.add(new SchemaReference(c, schemaName));
            }
        }
        return List.copyOf(schemas);
    }

    private List<String> getTableTypes(DatabaseMetaData databaseMetaData) throws SQLException {

        List<String> typeInfos = new ArrayList<>();
        try (ResultSet rs = databaseMetaData.getTableTypes()) {
            while (rs.next()) {
                final String tableTypeName = rs.getString("TABLE_TYPE");
                typeInfos.add(tableTypeName);
            }
        }

        return List.copyOf(typeInfos);
    }

    private List<TableDefinition> getTableDefinitions(DatabaseMetaData databaseMetaData) throws SQLException {
        return getTableDefinitions(databaseMetaData, List.of());
    }

    private List<TableDefinition> getTableDefinitions(DatabaseMetaData databaseMetaData, List<String> types)
            throws SQLException {

        String[] typesArr = typesArrayForFilterNull(types);

        return getTableDefinitions(databaseMetaData, null, null, null, typesArr);
    }

    private static String[] typesArrayForFilterNull(List<String> types) {
        String[] typesArr = null;
        if (types != null && !types.isEmpty()) {
            typesArr = types.toArray(String[]::new);
        }
        return typesArr;
    }

    private List<TableDefinition> getTableDefinitions(DatabaseMetaData databaseMetaData, CatalogReference catalog)
            throws SQLException {
        return getTableDefinitions(databaseMetaData, List.of());
    }

    private List<TableDefinition> getTableDefinitions(DatabaseMetaData databaseMetaData, CatalogReference catalog,
            List<String> types) throws SQLException {
        String[] typesArr = typesArrayForFilterNull(types);
        return getTableDefinitions(databaseMetaData, catalog.name(), null, null, typesArr);
    }

    private List<TableDefinition> getTableDefinitions(DatabaseMetaData databaseMetaData, SchemaReference schema)
            throws SQLException {
        return getTableDefinitions(databaseMetaData, schema, List.of());
    }

    private List<TableDefinition> getTableDefinitions(DatabaseMetaData databaseMetaData, SchemaReference schema,
            List<String> types) throws SQLException {
        String[] typesArr = typesArrayForFilterNull(types);

        String catalog = schema.catalog().map(CatalogReference::name).orElse(null);
        return getTableDefinitions(databaseMetaData, catalog, schema.name(), null, typesArr);
    }

    private List<TableDefinition> getTableDefinitions(DatabaseMetaData databaseMetaData, TableReference table)
            throws SQLException {

        Optional<SchemaReference> oSchema = table.schema();
        String schema = oSchema.map(SchemaReference::name).orElse(null);
        Optional<CatalogReference> oCatalog = oSchema.flatMap(SchemaReference::catalog);
        String catalog = oCatalog.map(CatalogReference::name).orElse(null);

        return getTableDefinitions(databaseMetaData, catalog, schema, table.name(), null);
    }

    private List<TableDefinition> getTableDefinitions(DatabaseMetaData databaseMetaData, String catalog,
            String schemaPattern, String tableNamePattern, String types[]) throws SQLException {

        List<TableDefinition> tabeDefinitions = new ArrayList<>();
        try (ResultSet rs = databaseMetaData.getTables(catalog, schemaPattern, tableNamePattern, types)) {
            int columnCount = rs.getMetaData().getColumnCount();
            Set<String> columnNames = new HashSet<>();
            for (int i = 1; i <= columnCount; i++) {

                String colName = rs.getMetaData().getColumnName(i);
                columnNames.add(colName);
            }
            while (rs.next()) {
                final Optional<String> oCatalogName = Optional.ofNullable(rs.getString("TABLE_CAT"));
                final Optional<String> oSchemaName = Optional.ofNullable(rs.getString("TABLE_SCHEM"));
                final String tableName = rs.getString("TABLE_NAME");
                final String tableType = rs.getString("TABLE_TYPE");
                final Optional<String> oRemarks = Optional.ofNullable(rs.getString("REMARKS"));

                final Optional<String> oTypeCat = getColumnValue(rs, columnNames, "TYPE_CAT");
                final Optional<String> oTypeSchema = getColumnValue(rs, columnNames, "TYPE_SCHEM");
                final Optional<String> oTypeName = getColumnValue(rs, columnNames, "TYPE_NAME");
                final Optional<String> oSelfRefColName = getColumnValue(rs, columnNames, "SELF_REFERENCING_COL_NAME");
                final Optional<String> oRefGen = getColumnValue(rs, columnNames, "REF_GENERATION");

                Optional<CatalogReference> oCatRef = oCatalogName.map(cn -> new CatalogReference(cn));
                Optional<SchemaReference> oSchemaRef = namespaceOf(oCatalogName, oSchemaName);

                TableReference tableReference = new TableReference(oSchemaRef, tableName, tableType);
                TableMetaData tableMetaData = new TableMetaDataRecord(oRemarks, oTypeCat, oTypeSchema, oTypeName,
                        oSelfRefColName, oRefGen);

                TableDefinition tableDefinition = new TableDefinitionRecord(tableReference, tableMetaData);
                tabeDefinitions.add(tableDefinition);
            }
        }

        return List.copyOf(tabeDefinitions);
    }

    private Optional<String> getColumnValue(ResultSet rs, Set<String> columnNames, String columnName)
            throws SQLException {
        if (!columnNames.contains(columnName)) {
            return Optional.empty();
        }
        String value = rs.getString(columnName);
        if (rs.wasNull()) {
            return Optional.empty();
        } else {
            return Optional.of(value);
        }
    }

    private boolean tableExists(DatabaseMetaData databaseMetaData, TableReference table) throws SQLException {

        Optional<SchemaReference> oSchema = table.schema();
        String schema = oSchema.map(SchemaReference::name).orElse(null);
        Optional<CatalogReference> oCatalog = oSchema.flatMap(SchemaReference::catalog);
        String catalog = oCatalog.map(CatalogReference::name).orElse(null);

        return tableExists(databaseMetaData, catalog, schema, table.name(), null);
    }

    private boolean tableExists(DatabaseMetaData databaseMetaData, String catalog, String schemaPattern,
            String tableNamePattern, String types[]) throws SQLException {

        try (ResultSet rs = databaseMetaData.getTables(catalog, schemaPattern, tableNamePattern, types)) {
            return rs.next();
        }
    }

    private List<TypeInfo> getTypeInfo(DatabaseMetaData databaseMetaData, MetadataProvider provider)
            throws SQLException {

        List<TypeInfo> typeInfos = new ArrayList<>();
        JdbcTypeCodes codes = JdbcTypeCodes.forDatabase(provider, databaseMetaData);
        try (ResultSet rs = databaseMetaData.getTypeInfo()) {
            while (rs.next()) {
                final String typeName = rs.getString("TYPE_NAME");
                final int dataType = rs.getInt("DATA_TYPE");
                final int precision = rs.getInt("PRECISION");
                final Optional<String> literalPrefix = Optional.ofNullable(rs.getString("LITERAL_PREFIX"));
                final Optional<String> literalSuffix = Optional.ofNullable(rs.getString("LITERAL_SUFFIX"));
                final Optional<String> createParams = Optional.ofNullable(rs.getString("CREATE_PARAMS"));
                final Nullable nullable = TypeInfo.Nullable.of(rs.getShort("NULLABLE"));
                final boolean caseSensitive = rs.getBoolean("CASE_SENSITIVE");
                final Searchable searchable = TypeInfo.Searchable.of(rs.getShort("SEARCHABLE"));
                final boolean unsignedAttribute = rs.getBoolean("UNSIGNED_ATTRIBUTE");
                final boolean fixedPrecScale = rs.getBoolean("FIXED_PREC_SCALE");
                final boolean autoIncrement = rs.getBoolean("AUTO_INCREMENT");
                final Optional<String> localTypeName = Optional.ofNullable(rs.getString("LOCAL_TYPE_NAME"));
                final short minimumScale = rs.getShort("MINIMUM_SCALE");
                final short maximumScale = rs.getShort("MAXIMUM_SCALE");
                final int numPrecRadix = rs.getInt("NUM_PREC_RADIX");

                JDBCType jdbcType = codes.jdbcType(dataType, typeName);
                TypeInfoRecord typeInfo = new TypeInfoRecord(typeName, jdbcType, precision, literalPrefix, literalSuffix,
                        createParams, nullable, caseSensitive, searchable, unsignedAttribute, fixedPrecScale,
                        autoIncrement, localTypeName, minimumScale, maximumScale, numPrecRadix);
                typeInfos.add(typeInfo);
            }
        }

        return List.copyOf(typeInfos);
    }

    protected static DatabaseInfo readDatabaseInfo(DatabaseMetaData databaseMetaData) {

        String productName = "";
        try {
            productName = databaseMetaData.getDatabaseProductName();
        } catch (SQLException e) {
            LOGGER.error("Exception while reading productName", e);
        }

        String productVersion = "";
        try {
            productVersion = databaseMetaData.getDatabaseProductVersion();
        } catch (SQLException e) {
            LOGGER.error("Exception while reading productVersion", e);
        }

        int majorVersion = 0;
        try {
            majorVersion = databaseMetaData.getDatabaseMajorVersion();
        } catch (SQLException e) {
            LOGGER.error("Exception while reading majorVersion", e);
        }

        int minorVersion = 0;
        try {
            minorVersion = databaseMetaData.getDatabaseMinorVersion();
        } catch (SQLException e) {
            LOGGER.error("Exception while reading minorVersion", e);
        }

        return new DatabaseInfoRecord(productName, productVersion, majorVersion, minorVersion);
    }

    protected static IdentifierInfo readIdentifierInfo(DatabaseMetaData databaseMetaData) {

        String quoteString = " ";
        boolean readOnly = true;
        int maxColumnNameLength = 0;
        Set<List<Integer>> supportedResultSetStyles = Set.of();
        try {
            quoteString = databaseMetaData.getIdentifierQuoteString();
            maxColumnNameLength = databaseMetaData.getMaxColumnNameLength();
            readOnly = databaseMetaData.isReadOnly();
            supportedResultSetStyles = supportedResultSetStyles(databaseMetaData);
        } catch (SQLException e) {
            LOGGER.error("Exception while reading quoteString", e);
        }
        return new IdentifierInfoRecord(quoteString, maxColumnNameLength, readOnly, supportedResultSetStyles);
    }

    private List<ColumnDefinition> getColumnDefinitions(DatabaseMetaData databaseMetaData, MetadataProvider provider)
            throws SQLException {
        return getColumnDefinitions(databaseMetaData, provider, null, null, null, null);

    }

    private List<ColumnDefinition> getColumnDefinitions(DatabaseMetaData databaseMetaData, MetadataProvider provider,
            TableReference table) throws SQLException {

        String sTable = table.name();
        Optional<SchemaReference> oSchema = table.schema();
        String schema = oSchema.map(SchemaReference::name).orElse(null);
        Optional<CatalogReference> oCatalog = oSchema.flatMap(SchemaReference::catalog);
        String catalog = oCatalog.map(CatalogReference::name).orElse(null);

        return getColumnDefinitions(databaseMetaData, provider, catalog, schema, sTable, null);
    }

    private List<ColumnDefinition> getColumnDefinitions(DatabaseMetaData databaseMetaData, MetadataProvider provider,
            ColumnReference column) throws SQLException {

        Optional<TableReference> oTable = column.table();
        String table = oTable.map(TableReference::name).orElse(null);
        Optional<SchemaReference> oSchema = oTable.flatMap(TableReference::schema);
        String schema = oSchema.map(SchemaReference::name).orElse(null);
        Optional<CatalogReference> oCatalog = oSchema.flatMap(SchemaReference::catalog);
        String catalog = oCatalog.map(CatalogReference::name).orElse(null);

        return getColumnDefinitions(databaseMetaData, provider, catalog, schema, table, column.name());
    }

    private List<ColumnDefinition> getColumnDefinitions(DatabaseMetaData databaseMetaData, MetadataProvider provider,
            String catalog, String schemaPattern, String tableNamePattern, String columnNamePattern)
            throws SQLException {
        List<ColumnDefinition> columnDefinitions = new ArrayList<>();
        JdbcTypeCodes codes = JdbcTypeCodes.forDatabase(provider, databaseMetaData);

        try (ResultSet rs = databaseMetaData.getColumns(catalog, schemaPattern, tableNamePattern, columnNamePattern);) {
            while (rs.next()) {
                // Left to right, in the column order of getColumns, as JDBC asks of a portable reader: Oracle
                // returns COLUMN_DEF (13) as a LONG stream that a read of any later column consumes, and reading
                // it afterwards fails with ORA-17027 "Stream has already been closed".

                final Optional<String> oCatalogName = Optional.ofNullable(rs.getString("TABLE_CAT"));
                final Optional<String> oSchemaName = Optional.ofNullable(rs.getString("TABLE_SCHEM"));
                final String tableName = rs.getString("TABLE_NAME");
                final String columName = rs.getString("COLUMN_NAME");
                final int dataType = rs.getInt("DATA_TYPE");

                final String typeName = rs.getString("TYPE_NAME");
                OptionalInt oColumnSize = OptionalInt.of(rs.getInt("COLUMN_SIZE"));

                if (rs.wasNull()) {
                    oColumnSize = OptionalInt.empty();
                }

                OptionalInt oDecimalDigits = OptionalInt.of(rs.getInt("DECIMAL_DIGITS"));
                if (rs.wasNull()) {
                    oDecimalDigits = OptionalInt.empty();
                }

                OptionalInt oNumPrecRadix = OptionalInt.of(rs.getInt("NUM_PREC_RADIX"));
                if (rs.wasNull()) {
                    oNumPrecRadix = OptionalInt.empty();
                }

                OptionalInt oNullable = OptionalInt.of(rs.getInt("NULLABLE"));
                if (rs.wasNull()) {
                    oNullable = OptionalInt.empty();
                }

                final Optional<String> remarks = Optional.ofNullable(rs.getString("REMARKS"));

                // Additional fields from JDBC spec
                final Optional<String> columnDefault = Optional.ofNullable(rs.getString("COLUMN_DEF"));

                OptionalInt oCharOctetLength = OptionalInt.of(rs.getInt("CHAR_OCTET_LENGTH"));
                if (rs.wasNull()) {
                    oCharOctetLength = OptionalInt.empty();
                }
                final ColumnMetaData.Nullability nullability = oNullable.isPresent()
                        ? ColumnMetaData.Nullability.of(oNullable.getAsInt())
                        : ColumnMetaData.Nullability.UNKNOWN;

                // IS_AUTOINCREMENT and IS_GENERATEDCOLUMN may not be available in all drivers
                ColumnMetaData.AutoIncrement autoIncrement = ColumnMetaData.AutoIncrement.UNKNOWN;
                ColumnMetaData.GeneratedColumn generatedColumn = ColumnMetaData.GeneratedColumn.UNKNOWN;
                try {
                    String isAutoIncrement = rs.getString("IS_AUTOINCREMENT");
                    autoIncrement = ColumnMetaData.AutoIncrement.ofString(isAutoIncrement);
                } catch (SQLException e) {
                    LOGGER.debug("IS_AUTOINCREMENT not available for column: {}.{}", tableName, columName);
                }
                try {
                    String isGeneratedColumn = rs.getString("IS_GENERATEDCOLUMN");
                    generatedColumn = ColumnMetaData.GeneratedColumn.ofString(isGeneratedColumn);
                } catch (SQLException e) {
                    LOGGER.debug("IS_GENERATEDCOLUMN not available for column: {}.{}", tableName, columName);
                }

                Optional<CatalogReference> oCatRef = oCatalogName.map(cn -> new CatalogReference(cn));
                Optional<SchemaReference> oSchemaRef = namespaceOf(oCatalogName, oSchemaName);

                JDBCType jdbcType = codes.jdbcType(dataType, typeName, tableName, columName);

                TableReference tableReference = new TableReference(oSchemaRef, tableName);

                ColumnReference columnReference = new ColumnReference(Optional.of(tableReference), columName);
                ColumnDefinition columnDefinition = new ColumnDefinitionRecord(columnReference, new ColumnMetaDataRecord(
                        jdbcType, typeName, oColumnSize, oDecimalDigits, oNumPrecRadix, nullability,
                        oCharOctetLength, remarks, columnDefault, autoIncrement, generatedColumn));

                columnDefinitions.add(columnDefinition);
            }
        }
        return List.copyOf(columnDefinitions);
    }

    private boolean columnExists(DatabaseMetaData databaseMetaData, ColumnReference column) throws SQLException {

        Optional<TableReference> oTable = column.table();
        String table = oTable.map(TableReference::name).orElse(null);
        Optional<SchemaReference> oSchema = oTable.flatMap(TableReference::schema);
        String schema = oSchema.map(SchemaReference::name).orElse(null);
        Optional<CatalogReference> oCatalog = oSchema.flatMap(SchemaReference::catalog);
        String catalog = oCatalog.map(CatalogReference::name).orElse(null);

        return columnExists(databaseMetaData, catalog, schema, table, column.name());
    }

    private boolean columnExists(DatabaseMetaData databaseMetaData, String catalog, String schemaPattern,
            String tableNamePattern, String columnNamePattern) throws SQLException {

        try (ResultSet rs = databaseMetaData.getColumns(catalog, schemaPattern, tableNamePattern, columnNamePattern)) {
            return rs.next();
        }
    }

    private List<ImportedKey> getImportedKeys(DatabaseMetaData databaseMetaData, TableReference table)
            throws SQLException {

        Optional<SchemaReference> oSchema = table.schema();
        String schema = oSchema.map(SchemaReference::name).orElse(null);
        Optional<CatalogReference> oCatalog = oSchema.flatMap(SchemaReference::catalog);
        String catalog = oCatalog.map(CatalogReference::name).orElse(null);
        return getImportedKeys(databaseMetaData, catalog, schema, table.name());
    }

    private List<ImportedKey> getImportedKeys(DatabaseMetaData databaseMetaData, String catalog, String schema,
            String tableName) throws SQLException {
        List<ImportedKey> importedKeys = new ArrayList<>();

        try (ResultSet rs = databaseMetaData.getImportedKeys(catalog, schema, tableName);) {
            while (rs.next()) {

                final Optional<String> oCatalogNamePK = Optional.ofNullable(rs.getString("PKTABLE_CAT"));
                final Optional<String> oSchemaNamePk = Optional.ofNullable(rs.getString("PKTABLE_SCHEM"));
                final String tableNamePk = rs.getString("PKTABLE_NAME");
                final String columNamePk = rs.getString("PKCOLUMN_NAME");

                final Optional<String> oCatalogNameFK = Optional.ofNullable(rs.getString("FKTABLE_CAT"));
                final Optional<String> oSchemaNameFk = Optional.ofNullable(rs.getString("FKTABLE_SCHEM"));
                final String tableNameFk = rs.getString("FKTABLE_NAME");
                final String columNameFk = rs.getString("FKCOLUMN_NAME");

                // Additional fields from JDBC spec
                final int keySeq = rs.getInt("KEY_SEQ");
                final int updateRule = rs.getInt("UPDATE_RULE");
                final int deleteRule = rs.getInt("DELETE_RULE");
                final String fkName = rs.getString("FK_NAME");
                final Optional<String> pkName = Optional.ofNullable(rs.getString("PK_NAME"));
                final int deferrability = rs.getInt("DEFERRABILITY");

                // PK
                Optional<CatalogReference> oCatRefPk = oCatalogNamePK.map(cn -> new CatalogReference(cn));
                Optional<SchemaReference> oSchemaRefPk = namespaceOf(oCatalogNamePK, oSchemaNamePk);
                TableReference tableReferencePk = new TableReference(oSchemaRefPk, tableNamePk);
                ColumnReference primaryKeyColumn = new ColumnReference(Optional.of(tableReferencePk), columNamePk);

                // FK
                Optional<CatalogReference> oCatRefFk = oCatalogNameFK.map(cn -> new CatalogReference(cn));
                Optional<SchemaReference> oSchemaRefFk = namespaceOf(oCatalogNameFK, oSchemaNameFk);
                TableReference tableReferenceFk = new TableReference(oSchemaRefFk, tableNameFk);
                ColumnReference foreignKeyColumn = new ColumnReference(Optional.of(tableReferenceFk), columNameFk);

                // Use FK_NAME from database if available, otherwise generate one
                String constraintName;
                if (fkName != null && !fkName.isBlank()) {
                    constraintName = fkName;
                } else {
                    StringBuilder sb = new StringBuilder();
                    sb.append("fk_").append(tableReferenceFk.name()).append("_").append(foreignKeyColumn.name())
                            .append("_").append(tableReferencePk.name()).append("_").append(primaryKeyColumn.name());
                    constraintName = sb.toString();
                }

                ImportedKey importedKey = new ImportedKeyRecord(
                        primaryKeyColumn,
                        foreignKeyColumn,
                        constraintName,
                        keySeq,
                        ImportedKey.ReferentialAction.of(updateRule),
                        ImportedKey.ReferentialAction.of(deleteRule),
                        pkName,
                        ImportedKey.Deferrability.of(deferrability));
                importedKeys.add(importedKey);
            }
        }
        return List.copyOf(importedKeys);
    }

    /**
     * @param databaseMetaData the database metadata
     * @param table the table reference
     * @return the primary key, or null if the table has no primary key
     * @throws SQLException if a database access error occurs
     */
    public PrimaryKey getPrimaryKey(DatabaseMetaData databaseMetaData, TableReference table) throws SQLException {
        Optional<SchemaReference> oSchema = table.schema();
        String schema = oSchema.map(SchemaReference::name).orElse(null);
        Optional<CatalogReference> oCatalog = oSchema.flatMap(SchemaReference::catalog);
        String catalog = oCatalog.map(CatalogReference::name).orElse(null);

        List<ColumnReference> columns = new ArrayList<>();
        String pkName = null;

        try (ResultSet rs = databaseMetaData.getPrimaryKeys(catalog, schema, table.name())) {
            // Results are ordered by COLUMN_NAME, but we need to order by KEY_SEQ
            // So we collect all columns first
            java.util.TreeMap<Integer, ColumnReference> orderedColumns = new java.util.TreeMap<>();

            while (rs.next()) {
                final String columnName = rs.getString("COLUMN_NAME");
                final int keySeq = rs.getInt("KEY_SEQ");
                pkName = rs.getString("PK_NAME"); // Same for all rows

                ColumnReference colRef = new ColumnReference(Optional.of(table), columnName);
                orderedColumns.put(keySeq, colRef);
            }

            // Add columns in KEY_SEQ order
            columns.addAll(orderedColumns.values());
        }

        if (columns.isEmpty()) {
            return null; // No primary key
        }

        return new PrimaryKeyRecord(table, List.copyOf(columns), Optional.ofNullable(pkName));
    }

    private static Set<List<Integer>> supportedResultSetStyles(DatabaseMetaData databaseMetaData) throws SQLException {
        Set<List<Integer>> supports = new HashSet<>();
        for (int type : RESULT_SET_TYPE_VALUES) {
            for (int concurrency : CONCURRENCY_VALUES) {
                if (databaseMetaData.supportsResultSetConcurrency(type, concurrency)) {
                    String driverName = databaseMetaData.getDriverName();
                    if (type != ResultSet.TYPE_FORWARD_ONLY && driverName.equals("JDBC-ODBC Bridge (odbcjt32.dll)")) {
                        // In JDK 1.6, the Jdbc-Odbc bridge announces
                        // that it can handle TYPE_SCROLL_INSENSITIVE
                        // but it does so by generating a 'COUNT(*)'
                        // query, and this query is invalid if the query
                        // contains a single-quote. So, override the
                        // driver.
                        continue;
                    }
                    supports.add(new ArrayList<>(Arrays.asList(type, concurrency)));
                }
            }
        }
        return supports;
    }

    private List<Procedure> getProcedures(DatabaseMetaData databaseMetaData, MetadataProvider provider)
            throws SQLException {
        return getProcedures(databaseMetaData, provider, null, null, null);
    }

    private List<Procedure> getProcedures(DatabaseMetaData databaseMetaData, MetadataProvider provider,
            String catalog, String schemaPattern, String procedureNamePattern) throws SQLException {
        List<Procedure> procedures = new ArrayList<>();
        JdbcTypeCodes codes = JdbcTypeCodes.forDatabase(provider, databaseMetaData);

        try (ResultSet rs = databaseMetaData.getProcedures(catalog, schemaPattern, procedureNamePattern)) {
            while (rs.next()) {
                final Optional<String> oCatalogName = Optional.ofNullable(rs.getString("PROCEDURE_CAT"));
                final Optional<String> oSchemaName = Optional.ofNullable(rs.getString("PROCEDURE_SCHEM"));
                final String procedureName = rs.getString("PROCEDURE_NAME");
                final Optional<String> remarks = Optional.ofNullable(rs.getString("REMARKS"));
                final int procedureType = rs.getInt("PROCEDURE_TYPE");
                final String specificName = rs.getString("SPECIFIC_NAME");

                Optional<CatalogReference> oCatRef = oCatalogName.map(CatalogReference::new);
                Optional<SchemaReference> oSchemaRef = namespaceOf(oCatalogName, oSchemaName);

                ProcedureReference reference = new ProcedureReference(oSchemaRef, procedureName, specificName);

                // Get procedure columns
                List<ProcedureColumn> columns = getProcedureColumns(databaseMetaData, codes,
                        oCatalogName.orElse(null), oSchemaName.orElse(null), procedureName, specificName);

                Procedure procedure = new ProcedureRecord(reference, Procedure.ProcedureType.of(procedureType), remarks,
                        columns, Optional.empty(), Optional.empty(), Optional.empty());
                procedures.add(procedure);
            }
        }

        return List.copyOf(procedures);
    }

    /**
     * The parameters of one procedure. The driver reports those of every procedure of the name; of
     * several (overloads) a row belongs to the one its {@code SPECIFIC_NAME} names. A row or a
     * procedure without a specific name belongs to every procedure of the name.
     */
    private List<ProcedureColumn> getProcedureColumns(DatabaseMetaData databaseMetaData, JdbcTypeCodes codes,
            String catalog, String schema, String procedureName, String specificName) throws SQLException {
        List<ProcedureColumn> columns = new ArrayList<>();

        try (ResultSet rs = databaseMetaData.getProcedureColumns(catalog, schema, procedureName, null)) {
            while (rs.next()) {
                final String columnName = rs.getString("COLUMN_NAME");
                final int columnType = rs.getInt("COLUMN_TYPE");
                final int dataType = rs.getInt("DATA_TYPE");
                final String typeName = rs.getString("TYPE_NAME");

                OptionalInt precision = OptionalInt.of(rs.getInt("PRECISION"));
                if (rs.wasNull()) {
                    precision = OptionalInt.empty();
                }

                OptionalInt scale = OptionalInt.of(rs.getInt("SCALE"));
                if (rs.wasNull()) {
                    scale = OptionalInt.empty();
                }

                OptionalInt radix = OptionalInt.of(rs.getInt("RADIX"));
                if (rs.wasNull()) {
                    radix = OptionalInt.empty();
                }

                final int nullable = rs.getInt("NULLABLE");
                final Optional<String> remarks = Optional.ofNullable(rs.getString("REMARKS"));
                final Optional<String> columnDefault = Optional.ofNullable(rs.getString("COLUMN_DEF"));
                final int ordinalPosition = rs.getInt("ORDINAL_POSITION");
                if (!ofRoutine(rs, specificName)) {
                    continue;
                }

                JDBCType jdbcType = codes.jdbcType(dataType, typeName, procedureName, columnName);

                ProcedureColumn column = new ProcedureColumnRecord(columnName, ProcedureColumn.ColumnType.of(columnType),
                        jdbcType, typeName, precision, scale, radix, ProcedureColumn.Nullability.of(nullable),
                        remarks, columnDefault, ordinalPosition);
                columns.add(column);
            }
        }

        return List.copyOf(columns);
    }

    private List<Function> getFunctions(DatabaseMetaData databaseMetaData, MetadataProvider provider)
            throws SQLException {
        return getFunctions(databaseMetaData, provider, null, null, null);
    }

    private List<Function> getFunctions(DatabaseMetaData databaseMetaData, MetadataProvider provider,
            String catalog, String schemaPattern, String functionNamePattern) throws SQLException {
        List<Function> functions = new ArrayList<>();
        JdbcTypeCodes codes = JdbcTypeCodes.forDatabase(provider, databaseMetaData);

        try (ResultSet rs = databaseMetaData.getFunctions(catalog, schemaPattern, functionNamePattern)) {
            while (rs.next()) {
                final Optional<String> oCatalogName = Optional.ofNullable(rs.getString("FUNCTION_CAT"));
                final Optional<String> oSchemaName = Optional.ofNullable(rs.getString("FUNCTION_SCHEM"));
                final String functionName = rs.getString("FUNCTION_NAME");
                final Optional<String> remarks = Optional.ofNullable(rs.getString("REMARKS"));
                final int functionType = rs.getInt("FUNCTION_TYPE");
                final String specificName = rs.getString("SPECIFIC_NAME");

                Optional<CatalogReference> oCatRef = oCatalogName.map(CatalogReference::new);
                Optional<SchemaReference> oSchemaRef = namespaceOf(oCatalogName, oSchemaName);

                FunctionReference reference = new FunctionReference(oSchemaRef, functionName, specificName);

                // Get function columns
                List<FunctionColumn> columns = getFunctionColumns(databaseMetaData, codes,
                        oCatalogName.orElse(null), oSchemaName.orElse(null), functionName, specificName);

                Function function = new FunctionRecord(reference, Function.FunctionType.of(functionType), remarks,
                        columns, Optional.empty(), Optional.empty(), Optional.empty());
                functions.add(function);
            }
        }

        return List.copyOf(functions);
    }

    /**
     * The parameters of one function; of several of the name (overloads) a row belongs to the one its
     * {@code SPECIFIC_NAME} names, as for {@link #getProcedureColumns}.
     */
    private List<FunctionColumn> getFunctionColumns(DatabaseMetaData databaseMetaData, JdbcTypeCodes codes,
            String catalog, String schema, String functionName, String specificName) throws SQLException {
        List<FunctionColumn> columns = new ArrayList<>();

        try (ResultSet rs = databaseMetaData.getFunctionColumns(catalog, schema, functionName, null)) {
            while (rs.next()) {
                final String columnName = rs.getString("COLUMN_NAME");
                final int columnType = rs.getInt("COLUMN_TYPE");
                final int dataType = rs.getInt("DATA_TYPE");
                final String typeName = rs.getString("TYPE_NAME");

                OptionalInt precision = OptionalInt.of(rs.getInt("PRECISION"));
                if (rs.wasNull()) {
                    precision = OptionalInt.empty();
                }

                OptionalInt scale = OptionalInt.of(rs.getInt("SCALE"));
                if (rs.wasNull()) {
                    scale = OptionalInt.empty();
                }

                OptionalInt radix = OptionalInt.of(rs.getInt("RADIX"));
                if (rs.wasNull()) {
                    radix = OptionalInt.empty();
                }

                final int nullable = rs.getInt("NULLABLE");
                final Optional<String> remarks = Optional.ofNullable(rs.getString("REMARKS"));

                OptionalInt charOctetLength = OptionalInt.of(rs.getInt("CHAR_OCTET_LENGTH"));
                if (rs.wasNull()) {
                    charOctetLength = OptionalInt.empty();
                }

                final int ordinalPosition = rs.getInt("ORDINAL_POSITION");
                if (!ofRoutine(rs, specificName)) {
                    continue;
                }

                JDBCType jdbcType = codes.jdbcType(dataType, typeName, functionName, columnName);

                FunctionColumn column = new FunctionColumnRecord(columnName, FunctionColumn.ColumnType.of(columnType),
                        jdbcType, typeName, precision, scale, radix, FunctionColumn.Nullability.of(nullable),
                        remarks, charOctetLength, ordinalPosition);
                columns.add(column);
            }
        }

        return List.copyOf(columns);
    }

    /**
     * Whether the parameter row {@code rs} is one of the routine {@code specificName} names: read
     * last in the row, as JDBC lists {@code SPECIFIC_NAME} last. A driver without the column, or a
     * routine or row without a specific name, leaves the row to every routine of the name.
     */
    private static boolean ofRoutine(ResultSet rs, String specificName) {
        if (specificName == null) {
            return true;
        }
        try {
            String rowSpecificName = rs.getString("SPECIFIC_NAME");
            return rowSpecificName == null || specificName.equals(rowSpecificName);
        } catch (SQLException e) {
            return true;
        }
    }

    private List<ImportedKey> getExportedKeys(DatabaseMetaData databaseMetaData, TableReference table)
            throws SQLException {
        Optional<SchemaReference> oSchema = table.schema();
        String schema = oSchema.map(SchemaReference::name).orElse(null);
        Optional<CatalogReference> oCatalog = oSchema.flatMap(SchemaReference::catalog);
        String catalog = oCatalog.map(CatalogReference::name).orElse(null);
        return getExportedKeys(databaseMetaData, catalog, schema, table.name());
    }

    private List<ImportedKey> getExportedKeys(DatabaseMetaData databaseMetaData, String catalog, String schema,
            String tableName) throws SQLException {
        List<ImportedKey> exportedKeys = new ArrayList<>();

        try (ResultSet rs = databaseMetaData.getExportedKeys(catalog, schema, tableName)) {
            while (rs.next()) {
                ImportedKey key = readForeignKeyFromResultSet(rs);
                exportedKeys.add(key);
            }
        }
        return List.copyOf(exportedKeys);
    }

    private List<ImportedKey> getCrossReference(DatabaseMetaData databaseMetaData, TableReference parentTable,
            TableReference foreignTable) throws SQLException {
        Optional<SchemaReference> parentSchema = parentTable.schema();
        String pSchema = parentSchema.map(SchemaReference::name).orElse(null);
        Optional<CatalogReference> parentCatalog = parentSchema.flatMap(SchemaReference::catalog);
        String pCatalog = parentCatalog.map(CatalogReference::name).orElse(null);

        Optional<SchemaReference> foreignSchema = foreignTable.schema();
        String fSchema = foreignSchema.map(SchemaReference::name).orElse(null);
        Optional<CatalogReference> foreignCatalog = foreignSchema.flatMap(SchemaReference::catalog);
        String fCatalog = foreignCatalog.map(CatalogReference::name).orElse(null);

        return getCrossReference(databaseMetaData, pCatalog, pSchema, parentTable.name(),
                fCatalog, fSchema, foreignTable.name());
    }

    private List<ImportedKey> getCrossReference(DatabaseMetaData databaseMetaData, String parentCatalog,
            String parentSchema, String parentTable, String foreignCatalog, String foreignSchema,
            String foreignTable) throws SQLException {
        List<ImportedKey> crossRefs = new ArrayList<>();

        try (ResultSet rs = databaseMetaData.getCrossReference(parentCatalog, parentSchema, parentTable,
                foreignCatalog, foreignSchema, foreignTable)) {
            while (rs.next()) {
                ImportedKey key = readForeignKeyFromResultSet(rs);
                crossRefs.add(key);
            }
        }
        return List.copyOf(crossRefs);
    }

    private ImportedKey readForeignKeyFromResultSet(ResultSet rs) throws SQLException {
        final Optional<String> oCatalogNamePK = Optional.ofNullable(rs.getString("PKTABLE_CAT"));
        final Optional<String> oSchemaNamePk = Optional.ofNullable(rs.getString("PKTABLE_SCHEM"));
        final String tableNamePk = rs.getString("PKTABLE_NAME");
        final String columNamePk = rs.getString("PKCOLUMN_NAME");

        final Optional<String> oCatalogNameFK = Optional.ofNullable(rs.getString("FKTABLE_CAT"));
        final Optional<String> oSchemaNameFk = Optional.ofNullable(rs.getString("FKTABLE_SCHEM"));
        final String tableNameFk = rs.getString("FKTABLE_NAME");
        final String columNameFk = rs.getString("FKCOLUMN_NAME");

        final int keySeq = rs.getInt("KEY_SEQ");
        final int updateRule = rs.getInt("UPDATE_RULE");
        final int deleteRule = rs.getInt("DELETE_RULE");
        final String fkName = rs.getString("FK_NAME");
        final Optional<String> pkName = Optional.ofNullable(rs.getString("PK_NAME"));
        final int deferrability = rs.getInt("DEFERRABILITY");

        // PK
        Optional<CatalogReference> oCatRefPk = oCatalogNamePK.map(CatalogReference::new);
        Optional<SchemaReference> oSchemaRefPk = namespaceOf(oCatalogNamePK, oSchemaNamePk);
        TableReference tableReferencePk = new TableReference(oSchemaRefPk, tableNamePk);
        ColumnReference primaryKeyColumn = new ColumnReference(Optional.of(tableReferencePk), columNamePk);

        // FK
        Optional<CatalogReference> oCatRefFk = oCatalogNameFK.map(CatalogReference::new);
        Optional<SchemaReference> oSchemaRefFk = namespaceOf(oCatalogNameFK, oSchemaNameFk);
        TableReference tableReferenceFk = new TableReference(oSchemaRefFk, tableNameFk);
        ColumnReference foreignKeyColumn = new ColumnReference(Optional.of(tableReferenceFk), columNameFk);

        // Use FK_NAME from database if available, otherwise generate one
        String constraintName;
        if (fkName != null && !fkName.isBlank()) {
            constraintName = fkName;
        } else {
            StringBuilder sb = new StringBuilder();
            sb.append("fk_").append(tableReferenceFk.name()).append("_").append(foreignKeyColumn.name())
                    .append("_").append(tableReferencePk.name()).append("_").append(primaryKeyColumn.name());
            constraintName = sb.toString();
        }

        return new ImportedKeyRecord(
                primaryKeyColumn,
                foreignKeyColumn,
                constraintName,
                keySeq,
                ImportedKey.ReferentialAction.of(updateRule),
                ImportedKey.ReferentialAction.of(deleteRule),
                pkName,
                ImportedKey.Deferrability.of(deferrability));
    }

    private List<UserDefinedType> getUDTs(DatabaseMetaData databaseMetaData, MetadataProvider provider,
            String catalog, String schemaPattern, String typeNamePattern, int[] types) throws SQLException {
        List<UserDefinedType> result = new ArrayList<>();
        JdbcTypeCodes codes = JdbcTypeCodes.forDatabase(provider, databaseMetaData);
        try (ResultSet rs = databaseMetaData.getUDTs(catalog, schemaPattern, typeNamePattern, types)) {
            while (rs.next()) {
                Optional<String> oCat = Optional.ofNullable(rs.getString("TYPE_CAT"));
                Optional<String> oSchema = Optional.ofNullable(rs.getString("TYPE_SCHEM"));
                String typeName = rs.getString("TYPE_NAME");
                String className = rs.getString("CLASS_NAME");
                int dataType = rs.getInt("DATA_TYPE");
                Optional<String> remarks = Optional.ofNullable(rs.getString("REMARKS"));

                JDBCType jdbcType = codes.jdbcType(dataType, typeName, oSchema.orElse(null), typeName);
                Optional<CatalogReference> catRef = oCat.map(CatalogReference::new);
                Optional<SchemaReference> schemaRef = namespaceOf(oCat, oSchema);
                result.add(new UserDefinedTypeRecord(
                        new UserDefinedTypeReference(schemaRef, typeName),
                        className, jdbcType, remarks));
            }
        }
        return List.copyOf(result);
    }

    private List<BestRowIdentifier> getBestRowIdentifier(DatabaseMetaData databaseMetaData, MetadataProvider provider,
            TableReference table, int scope, boolean nullable) throws SQLException {
        Optional<SchemaReference> oSchema = table.schema();
        String schema = oSchema.map(SchemaReference::name).orElse(null);
        String catalog = oSchema.flatMap(SchemaReference::catalog).map(CatalogReference::name).orElse(null);

        List<BestRowIdentifier> result = new ArrayList<>();
        JdbcTypeCodes codes = JdbcTypeCodes.forDatabase(provider, databaseMetaData);
        try (ResultSet rs = databaseMetaData.getBestRowIdentifier(catalog, schema, table.name(), scope, nullable)) {
            while (rs.next()) {
                int scopeVal = rs.getInt("SCOPE");
                String columnName = rs.getString("COLUMN_NAME");
                int dataType = rs.getInt("DATA_TYPE");
                String typeName = rs.getString("TYPE_NAME");

                OptionalInt columnSize = optInt(rs, "COLUMN_SIZE");
                OptionalInt decimalDigits = optShort(rs, "DECIMAL_DIGITS");
                int pseudoCol = rs.getInt("PSEUDO_COLUMN");

                ColumnReference colRef = new ColumnReference(Optional.of(table), columnName);
                result.add(new BestRowIdentifierRecord(colRef,
                        BestRowIdentifier.Scope.of(scopeVal),
                        codes.jdbcType(dataType, typeName, table.name(), columnName),
                        typeName,
                        columnSize,
                        decimalDigits,
                        BestRowIdentifier.PseudoColumnKind.of(pseudoCol)));
            }
        }
        return List.copyOf(result);
    }

    private List<VersionColumn> getVersionColumns(DatabaseMetaData databaseMetaData, MetadataProvider provider,
            TableReference table) throws SQLException {
        Optional<SchemaReference> oSchema = table.schema();
        String schema = oSchema.map(SchemaReference::name).orElse(null);
        String catalog = oSchema.flatMap(SchemaReference::catalog).map(CatalogReference::name).orElse(null);

        List<VersionColumn> result = new ArrayList<>();
        JdbcTypeCodes codes = JdbcTypeCodes.forDatabase(provider, databaseMetaData);
        try (ResultSet rs = databaseMetaData.getVersionColumns(catalog, schema, table.name())) {
            while (rs.next()) {
                String columnName = rs.getString("COLUMN_NAME");
                int dataType = rs.getInt("DATA_TYPE");
                String typeName = rs.getString("TYPE_NAME");
                OptionalInt columnSize = optInt(rs, "COLUMN_SIZE");
                OptionalInt decimalDigits = optShort(rs, "DECIMAL_DIGITS");
                int pseudoCol = rs.getInt("PSEUDO_COLUMN");

                ColumnReference colRef = new ColumnReference(Optional.of(table), columnName);
                result.add(new VersionColumnRecord(colRef,
                        codes.jdbcType(dataType, typeName, table.name(), columnName),
                        typeName,
                        columnSize,
                        decimalDigits,
                        VersionColumn.PseudoColumnKind.of(pseudoCol)));
            }
        }
        return List.copyOf(result);
    }

    private List<PseudoColumn> getPseudoColumns(DatabaseMetaData databaseMetaData, MetadataProvider provider,
            String catalog, String schemaPattern, String tableNamePattern, String columnNamePattern)
            throws SQLException {
        List<PseudoColumn> result = new ArrayList<>();
        JdbcTypeCodes codes = JdbcTypeCodes.forDatabase(provider, databaseMetaData);
        try (ResultSet rs = databaseMetaData.getPseudoColumns(catalog, schemaPattern, tableNamePattern,
                columnNamePattern)) {
            while (rs.next()) {
                Optional<String> oCat = Optional.ofNullable(rs.getString("TABLE_CAT"));
                Optional<String> oSchema = Optional.ofNullable(rs.getString("TABLE_SCHEM"));
                String tableName = rs.getString("TABLE_NAME");
                String columnName = rs.getString("COLUMN_NAME");
                int dataType = rs.getInt("DATA_TYPE");

                OptionalInt columnSize = optInt(rs, "COLUMN_SIZE");
                OptionalInt decimalDigits = optInt(rs, "DECIMAL_DIGITS");
                OptionalInt numPrecRadix = optInt(rs, "NUM_PREC_RADIX");
                Optional<String> remarks = Optional.ofNullable(rs.getString("REMARKS"));
                OptionalInt charOctetLength = optInt(rs, "CHAR_OCTET_LENGTH");
                Optional<String> isNullable = Optional.ofNullable(rs.getString("IS_NULLABLE"));
                String columnUsage = rs.getString("COLUMN_USAGE");

                Optional<CatalogReference> catRef = oCat.map(CatalogReference::new);
                Optional<SchemaReference> schemaRef = namespaceOf(oCat, oSchema);
                TableReference tableRef = new TableReference(schemaRef, tableName);
                ColumnReference colRef = new ColumnReference(Optional.of(tableRef), columnName);

                result.add(new PseudoColumnRecord(colRef, codes.jdbcType(dataType, null, tableName, columnName),
                        columnSize, decimalDigits, numPrecRadix, remarks, charOctetLength, isNullable, columnUsage));
            }
        }
        return List.copyOf(result);
    }

    private List<TablePrivilege> getTablePrivileges(DatabaseMetaData databaseMetaData, String catalog,
            String schemaPattern, String tableNamePattern) throws SQLException {
        List<TablePrivilege> result = new ArrayList<>();
        try (ResultSet rs = databaseMetaData.getTablePrivileges(catalog, schemaPattern, tableNamePattern)) {
            while (rs.next()) {
                Optional<String> oCat = Optional.ofNullable(rs.getString("TABLE_CAT"));
                Optional<String> oSchema = Optional.ofNullable(rs.getString("TABLE_SCHEM"));
                String tableName = rs.getString("TABLE_NAME");
                Optional<String> grantor = Optional.ofNullable(rs.getString("GRANTOR"));
                String grantee = rs.getString("GRANTEE");
                String privilege = rs.getString("PRIVILEGE");
                Optional<String> isGrantable = Optional.ofNullable(rs.getString("IS_GRANTABLE"));

                Optional<CatalogReference> catRef = oCat.map(CatalogReference::new);
                Optional<SchemaReference> schemaRef = namespaceOf(oCat, oSchema);
                TableReference tableRef = new TableReference(schemaRef, tableName);

                result.add(new TablePrivilegeRecord(tableRef, grantor, grantee, privilege, isGrantable));
            }
        }
        return List.copyOf(result);
    }

    private List<ColumnPrivilege> getColumnPrivileges(DatabaseMetaData databaseMetaData, TableReference table,
            String columnNamePattern) throws SQLException {
        Optional<SchemaReference> oSchema = table.schema();
        String schema = oSchema.map(SchemaReference::name).orElse(null);
        String catalog = oSchema.flatMap(SchemaReference::catalog).map(CatalogReference::name).orElse(null);

        List<ColumnPrivilege> result = new ArrayList<>();
        try (ResultSet rs = databaseMetaData.getColumnPrivileges(catalog, schema, table.name(), columnNamePattern)) {
            while (rs.next()) {
                String columnName = rs.getString("COLUMN_NAME");
                Optional<String> grantor = Optional.ofNullable(rs.getString("GRANTOR"));
                String grantee = rs.getString("GRANTEE");
                String privilege = rs.getString("PRIVILEGE");
                Optional<String> isGrantable = Optional.ofNullable(rs.getString("IS_GRANTABLE"));

                ColumnReference colRef = new ColumnReference(Optional.of(table), columnName);
                result.add(new ColumnPrivilegeRecord(colRef, grantor, grantee, privilege, isGrantable));
            }
        }
        return List.copyOf(result);
    }

    private List<SuperType> getSuperTypes(DatabaseMetaData databaseMetaData, String catalog, String schemaPattern,
            String typeNamePattern) throws SQLException {
        List<SuperType> result = new ArrayList<>();
        try (ResultSet rs = databaseMetaData.getSuperTypes(catalog, schemaPattern, typeNamePattern)) {
            while (rs.next()) {
                Optional<String> oTypeCat = Optional.ofNullable(rs.getString("TYPE_CAT"));
                Optional<String> oTypeSchema = Optional.ofNullable(rs.getString("TYPE_SCHEM"));
                String typeName = rs.getString("TYPE_NAME");
                Optional<String> oSuperCat = Optional.ofNullable(rs.getString("SUPERTYPE_CAT"));
                Optional<String> oSuperSchema = Optional.ofNullable(rs.getString("SUPERTYPE_SCHEM"));
                String superTypeName = rs.getString("SUPERTYPE_NAME");

                Optional<CatalogReference> typeCatRef = oTypeCat.map(CatalogReference::new);
                Optional<SchemaReference> typeSchemaRef = oTypeSchema.map(sn -> new SchemaReference(typeCatRef, sn));
                Optional<CatalogReference> superCatRef = oSuperCat.map(CatalogReference::new);
                Optional<SchemaReference> superSchemaRef = oSuperSchema
                        .map(sn -> new SchemaReference(superCatRef, sn));

                result.add(new SuperTypeRecord(typeName, typeSchemaRef, superTypeName, superSchemaRef));
            }
        }
        return List.copyOf(result);
    }

    private List<SuperTable> getSuperTables(DatabaseMetaData databaseMetaData, String catalog, String schemaPattern,
            String tableNamePattern) throws SQLException {
        List<SuperTable> result = new ArrayList<>();
        try (ResultSet rs = databaseMetaData.getSuperTables(catalog, schemaPattern, tableNamePattern)) {
            while (rs.next()) {
                Optional<String> oCat = Optional.ofNullable(rs.getString("TABLE_CAT"));
                Optional<String> oSchema = Optional.ofNullable(rs.getString("TABLE_SCHEM"));
                String tableName = rs.getString("TABLE_NAME");
                String superTableName = rs.getString("SUPERTABLE_NAME");

                Optional<CatalogReference> catRef = oCat.map(CatalogReference::new);
                Optional<SchemaReference> schemaRef = namespaceOf(oCat, oSchema);
                TableReference tableRef = new TableReference(schemaRef, tableName);

                result.add(new SuperTableRecord(tableRef, superTableName));
            }
        }
        return List.copyOf(result);
    }

    private static OptionalInt optInt(ResultSet rs, String column) throws SQLException {
        int v = rs.getInt(column);
        return rs.wasNull() ? OptionalInt.empty() : OptionalInt.of(v);
    }

    private static OptionalInt optShort(ResultSet rs, String column) throws SQLException {
        short v = rs.getShort(column);
        return rs.wasNull() ? OptionalInt.empty() : OptionalInt.of(v);
    }

    // ================================================================
    // Modern (Connection, MetadataProvider, …) surface
    // Each method consults the provider first; on Optional.empty the
    // private (DatabaseMetaData, …) helper above handles the JDBC fallback.
    // ================================================================

    @Override
    public List<CatalogReference> getCatalogs(Connection connection, MetadataProvider provider) throws SQLException {
        return provider.getAllCatalogs(connection)
                .orElseGet(() -> invokeJdbc(() -> getCatalogs(connection.getMetaData())));
    }

    @Override
    public List<SchemaReference> getSchemas(Connection connection, MetadataProvider provider, String catalog)
            throws SQLException {
        return provider.getAllSchemas(connection, catalog)
                .orElseGet(() -> invokeJdbc(() -> {
                    CatalogReference catRef = catalog == null ? null : new CatalogReference(catalog);
                    return getSchemas(connection.getMetaData(), catRef);
                }));
    }

    @Override
    public List<String> getTableTypes(Connection connection, MetadataProvider provider) throws SQLException {
        return provider.getAllTableTypes(connection)
                .orElseGet(() -> invokeJdbc(() -> getTableTypes(connection.getMetaData())));
    }

    @Override
    public List<TypeInfo> getTypeInfo(Connection connection, MetadataProvider provider) throws SQLException {
        return provider.getAllTypeInfo(connection)
                .orElseGet(() -> invokeJdbc(() -> getTypeInfo(connection.getMetaData(), provider)));
    }

    @Override
    public List<TableDefinition> getTableDefinitions(Connection connection, MetadataProvider provider, String catalog,
            String schemaPattern, String tableNamePattern, String[] types) throws SQLException {
        return provider.getAllTableDefinitions(connection, catalog, schemaPattern, tableNamePattern, types)
                .orElseGet(() -> invokeJdbc(() -> getTableDefinitions(connection.getMetaData(),
                        catalog, schemaPattern, tableNamePattern, types)));
    }

    @Override
    public boolean tableExists(Connection connection, MetadataProvider provider, TableReference table)
            throws SQLException {
        return tableExists(connection.getMetaData(), table);
    }

    @Override
    public boolean tableExists(Connection connection, MetadataProvider provider, String catalog, String schemaPattern,
            String tableNamePattern, String[] types) throws SQLException {
        return tableExists(connection.getMetaData(), catalog, schemaPattern, tableNamePattern, types);
    }

    @Override
    public List<ColumnDefinition> getColumnDefinitions(Connection connection, MetadataProvider provider, String catalog,
            String schemaPattern, String tableNamePattern, String columnNamePattern) throws SQLException {
        return provider.getAllColumnDefinitions(connection, catalog, schemaPattern, tableNamePattern, columnNamePattern)
                .orElseGet(() -> invokeJdbc(() -> getColumnDefinitions(connection.getMetaData(), provider,
                        catalog, schemaPattern, tableNamePattern, columnNamePattern)));
    }

    @Override
    public boolean columnExists(Connection connection, MetadataProvider provider, String catalog, String schemaPattern,
            String tableNamePattern, String columnNamePattern) throws SQLException {
        return columnExists(connection.getMetaData(), catalog, schemaPattern, tableNamePattern, columnNamePattern);
    }

    @Override
    public boolean columnExists(Connection connection, MetadataProvider provider, ColumnReference column)
            throws SQLException {
        return columnExists(connection.getMetaData(), column);
    }

    @Override
    public List<ImportedKey> getImportedKeys(Connection connection, MetadataProvider provider, String catalog,
            String schema, String tableName) throws SQLException {
        Optional<List<ImportedKey>> allOpt = provider.getAllImportedKeys(connection, catalog, schema);
        if (allOpt.isPresent()) {
            List<ImportedKey> all = allOpt.get();
            List<ImportedKey> result = new ArrayList<>();
            for (ImportedKey k : all) {
                if (k.foreignKeyColumn().table().isPresent()
                        && tableName.equals(k.foreignKeyColumn().table().get().name())) {
                    result.add(k);
                }
            }
            return List.copyOf(result);
        }
        return getImportedKeys(connection.getMetaData(), catalog, schema, tableName);
    }

    @Override
    public List<ImportedKey> getExportedKeys(Connection connection, MetadataProvider provider, String catalog,
            String schema, String tableName) throws SQLException {
        Optional<List<ImportedKey>> perTable = provider.getExportedKeys(connection, catalog, schema, tableName);
        if (perTable.isPresent()) {
            return perTable.get();
        }
        Optional<List<ImportedKey>> allOpt = provider.getAllExportedKeys(connection, catalog, schema);
        if (allOpt.isPresent()) {
            List<ImportedKey> all = allOpt.get();
            List<ImportedKey> result = new ArrayList<>();
            for (ImportedKey k : all) {
                if (k.primaryKeyColumn().table().isPresent()
                        && tableName.equals(k.primaryKeyColumn().table().get().name())) {
                    result.add(k);
                }
            }
            return List.copyOf(result);
        }
        return getExportedKeys(connection.getMetaData(), catalog, schema, tableName);
    }

    @Override
    public List<ImportedKey> getCrossReference(Connection connection, MetadataProvider provider, String parentCatalog,
            String parentSchema, String parentTable, String foreignCatalog, String foreignSchema, String foreignTable)
            throws SQLException {
        return provider.getCrossReference(connection, parentCatalog, parentSchema, parentTable,
                        foreignCatalog, foreignSchema, foreignTable)
                .orElseGet(() -> invokeJdbc(() -> getCrossReference(connection.getMetaData(),
                        parentCatalog, parentSchema, parentTable,
                        foreignCatalog, foreignSchema, foreignTable)));
    }

    @Override
    public List<Procedure> getProcedures(Connection connection, MetadataProvider provider) throws SQLException {
        return getProcedures(connection.getMetaData(), provider);
    }

    @Override
    public List<Procedure> getProcedures(Connection connection, MetadataProvider provider, String catalog,
            String schemaPattern, String procedureNamePattern) throws SQLException {
        return getProcedures(connection.getMetaData(), provider, catalog, schemaPattern, procedureNamePattern);
    }

    @Override
    public List<Function> getFunctions(Connection connection, MetadataProvider provider) throws SQLException {
        return getFunctions(connection.getMetaData(), provider);
    }

    @Override
    public List<Function> getFunctions(Connection connection, MetadataProvider provider, String catalog,
            String schemaPattern, String functionNamePattern) throws SQLException {
        return getFunctions(connection.getMetaData(), provider, catalog, schemaPattern, functionNamePattern);
    }

    @Override
    public List<UserDefinedType> getUDTs(Connection connection, MetadataProvider provider, String catalog,
            String schemaPattern, String typeNamePattern, int[] types) throws SQLException {
        return provider.getAllUDTs(connection, catalog, schemaPattern, typeNamePattern, types)
                .orElseGet(() -> invokeJdbc(() -> getUDTs(connection.getMetaData(), provider,
                        catalog, schemaPattern, typeNamePattern, types)));
    }

    @Override
    public List<BestRowIdentifier> getBestRowIdentifier(Connection connection, MetadataProvider provider,
            TableReference table, int scope, boolean nullable) throws SQLException {
        String schema = table.schema().map(SchemaReference::name).orElse(null);
        String catalog = table.schema().flatMap(SchemaReference::catalog).map(CatalogReference::name).orElse(null);
        return provider.getBestRowIdentifier(connection, catalog, schema, table.name(), scope, nullable)
                .orElseGet(() -> invokeJdbc(
                        () -> getBestRowIdentifier(connection.getMetaData(), provider, table, scope, nullable)));
    }

    @Override
    public List<VersionColumn> getVersionColumns(Connection connection, MetadataProvider provider, TableReference table)
            throws SQLException {
        String schema = table.schema().map(SchemaReference::name).orElse(null);
        String catalog = table.schema().flatMap(SchemaReference::catalog).map(CatalogReference::name).orElse(null);
        return provider.getVersionColumns(connection, catalog, schema, table.name())
                .orElseGet(() -> invokeJdbc(() -> getVersionColumns(connection.getMetaData(), provider, table)));
    }

    @Override
    public List<PseudoColumn> getPseudoColumns(Connection connection, MetadataProvider provider, String catalog,
            String schemaPattern, String tableNamePattern, String columnNamePattern) throws SQLException {
        return provider.getAllPseudoColumns(connection, catalog, schemaPattern, tableNamePattern, columnNamePattern)
                .orElseGet(() -> invokeJdbc(() -> getPseudoColumns(connection.getMetaData(), provider,
                        catalog, schemaPattern, tableNamePattern, columnNamePattern)));
    }

    @Override
    public List<TablePrivilege> getTablePrivileges(Connection connection, MetadataProvider provider, String catalog,
            String schemaPattern, String tableNamePattern) throws SQLException {
        return provider.getAllTablePrivileges(connection, catalog, schemaPattern, tableNamePattern)
                .orElseGet(() -> invokeJdbc(() -> getTablePrivileges(connection.getMetaData(),
                        catalog, schemaPattern, tableNamePattern)));
    }

    @Override
    public List<ColumnPrivilege> getColumnPrivileges(Connection connection, MetadataProvider provider,
            TableReference table, String columnNamePattern) throws SQLException {
        String schema = table.schema().map(SchemaReference::name).orElse(null);
        String catalog = table.schema().flatMap(SchemaReference::catalog).map(CatalogReference::name).orElse(null);
        return provider.getColumnPrivileges(connection, catalog, schema, table.name(), columnNamePattern)
                .orElseGet(() -> invokeJdbc(() -> getColumnPrivileges(connection.getMetaData(), table, columnNamePattern)));
    }

    @Override
    public List<SuperType> getSuperTypes(Connection connection, MetadataProvider provider, String catalog,
            String schemaPattern, String typeNamePattern) throws SQLException {
        return provider.getAllSuperTypes(connection, catalog, schemaPattern, typeNamePattern)
                .orElseGet(() -> invokeJdbc(() -> getSuperTypes(connection.getMetaData(),
                        catalog, schemaPattern, typeNamePattern)));
    }

    @Override
    public List<SuperTable> getSuperTables(Connection connection, MetadataProvider provider, String catalog,
            String schemaPattern, String tableNamePattern) throws SQLException {
        return provider.getAllSuperTables(connection, catalog, schemaPattern, tableNamePattern)
                .orElseGet(() -> invokeJdbc(() -> getSuperTables(connection.getMetaData(),
                        catalog, schemaPattern, tableNamePattern)));
    }

    private static <T> T invokeJdbc(SqlSupplier<T> supplier) {
        try {
            return supplier.get();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    @FunctionalInterface
    private interface SqlSupplier<T> {
        T get() throws SQLException;
    }

}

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
package org.eclipse.daanse.sql.dialect.db.mssqlserver.metadata;

import java.sql.Connection;
import java.sql.JDBCType;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.eclipse.daanse.sql.dialect.db.common.metadata.DriverMetadata;
import org.eclipse.daanse.sql.dialect.db.common.metadata.PassedOver;
import org.eclipse.daanse.sql.dialect.db.common.metadata.SystemSchemas;
import org.eclipse.daanse.sql.jdbc.api.MetadataProvider;
import org.eclipse.daanse.sql.jdbc.api.MetadataScope;
import org.eclipse.daanse.sql.jdbc.api.meta.IndexInfo;
import org.eclipse.daanse.sql.jdbc.api.meta.IndexInfoItem;
import org.eclipse.daanse.sql.jdbc.api.schema.CheckConstraint;
import org.eclipse.daanse.sql.jdbc.api.schema.ColumnPrivilege;
import org.eclipse.daanse.sql.model.schema.ColumnDefinition;
import org.eclipse.daanse.sql.model.schema.ColumnReference;
import org.eclipse.daanse.sql.jdbc.api.schema.Function;
import org.eclipse.daanse.sql.jdbc.api.schema.FunctionColumn;
import org.eclipse.daanse.sql.jdbc.api.schema.FunctionReference;
import org.eclipse.daanse.sql.jdbc.api.schema.ImportedKey;
import org.eclipse.daanse.sql.jdbc.api.schema.Partition;
import org.eclipse.daanse.sql.jdbc.api.schema.PartitionMethod;
import org.eclipse.daanse.sql.model.schema.PrimaryKey;
import org.eclipse.daanse.sql.jdbc.api.schema.Procedure;
import org.eclipse.daanse.sql.jdbc.api.schema.ProcedureColumn;
import org.eclipse.daanse.sql.jdbc.api.schema.ProcedureReference;
import org.eclipse.daanse.sql.jdbc.api.schema.PseudoColumn;
import org.eclipse.daanse.sql.model.schema.CatalogReference;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.jdbc.api.schema.Sequence;
import org.eclipse.daanse.sql.jdbc.api.schema.SequenceReference;
import org.eclipse.daanse.sql.jdbc.api.schema.Synonym;
import org.eclipse.daanse.sql.jdbc.api.schema.SynonymReference;
import org.eclipse.daanse.sql.jdbc.api.schema.TableDefinition;
import org.eclipse.daanse.sql.jdbc.api.schema.TablePrivilege;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.eclipse.daanse.sql.model.schema.Trigger.TriggerEvent;
import org.eclipse.daanse.sql.model.schema.Trigger.TriggerTiming;
import org.eclipse.daanse.sql.model.schema.Trigger;
import org.eclipse.daanse.sql.model.schema.TriggerReference;
import org.eclipse.daanse.sql.jdbc.api.schema.UniqueConstraint;
import org.eclipse.daanse.sql.jdbc.api.schema.UserDefinedType;
import org.eclipse.daanse.sql.jdbc.api.schema.UserDefinedTypeReference;
import org.eclipse.daanse.sql.jdbc.api.schema.ViewDefinition;
import org.eclipse.daanse.sql.jdbc.record.schema.CheckConstraintRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ColumnPrivilegeRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.FunctionColumnRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.FunctionRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ImportedKeyRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.IndexInfoItemRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.IndexInfoRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.PartitionRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.PrimaryKeyRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ProcedureColumnRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ProcedureRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.PseudoColumnRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.SequenceRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.SynonymRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.TablePrivilegeRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.TriggerRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.UniqueConstraintRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.UserDefinedTypeRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ViewDefinitionRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The MicrosoftSqlServer system-catalog/{@code information_schema} reader — the
 * {@link MetadataProvider} overrides extracted 1:1 from the SQL dialect (reading only,
 * no spelling).
 *
 * <p>
 * SQL Server keeps a comment as the extended property {@code MS_Description} of the object, and
 * its JDBC driver reports no {@code REMARKS}. The provider reads the comments of tables, views,
 * their columns, routines, their parameters and user-defined types from
 * {@code sys.extended_properties}, in one query with the objects or one for a schema, and reports
 * them as their remarks. Tables and columns are those the driver reports, with the comments
 * added.
 * </p>
 * <p>
 * SQL Server shows a user only the metadata of the objects it owns or holds a right on (metadata
 * visibility): its catalog views read the same in both scopes, and the database decides what they
 * show. A connection reads in {@link MetadataScope#DATABASE} where it holds {@code VIEW DEFINITION}
 * on the database, which shows it every object, principal, membership and grant; without it, it
 * reads in {@link MetadataScope#USER}. Every user sees the name of every schema, so in
 * {@link MetadataScope#USER} the schemas are those holding an object the user sees.
 * </p>
 */
public class MicrosoftSqlServerMetadataProvider implements MetadataProvider {

    private static final Logger LOGGER = LoggerFactory.getLogger(MicrosoftSqlServerMetadataProvider.class);

    /**
     * SQL Server's type codes outside {@link java.sql.Types} as its driver reports them in the
     * metadata: those of SQL Server's ODBC types, passed on. They are not the codes of
     * {@code microsoft.sql.Types}, which are for binding a value: there {@code -150} is
     * {@code SMALLDATETIME}, {@code -156} {@code SQL_VARIANT} and {@code -157} {@code GEOMETRY}.
     */
    static final Map<Integer, JDBCType> TYPE_CODES = Map.ofEntries(
            Map.entry(-150, JDBCType.OTHER), // sql_variant
            Map.entry(-153, JDBCType.STRUCT), // a table type, of a table-valued parameter
            Map.entry(-155, JDBCType.TIMESTAMP_WITH_TIMEZONE), // datetimeoffset
            Map.entry(-156, JDBCType.OTHER), // vector
            Map.entry(-157, JDBCType.OTHER)); // json

    private final MetadataScope scope;

    public MicrosoftSqlServerMetadataProvider() {
        this(MetadataScope.DATABASE);
    }

    public MicrosoftSqlServerMetadataProvider(MetadataScope scope) {
        this.scope = Objects.requireNonNull(scope, "scope");
    }

    @Override
    public MetadataProvider withScope(MetadataScope other) {
        return other == scope ? this : new MicrosoftSqlServerMetadataProvider(other);
    }

    @Override
    public MetadataScope scope() {
        return scope;
    }

    @Override
    public MetadataScope effectiveScope(Connection connection) throws SQLException {
        if (scope != MetadataScope.DATABASE) {
            return scope;
        }
        // HAS_PERMS_BY_NAME counts a grant to a role of the user too, as db_owner holds it.
        try (PreparedStatement ps = connection
                .prepareStatement("SELECT HAS_PERMS_BY_NAME(DB_NAME(), 'DATABASE', 'VIEW DEFINITION')");
                ResultSet rs = ps.executeQuery()) {
            return rs.next() && rs.getInt(1) == 1 ? MetadataScope.DATABASE : MetadataScope.USER;
        }
    }

    @Override
    public String scopeRequirement() {
        return "VIEW DEFINITION on the database";
    }

    /** The codes SQL Server's driver reports beyond those of {@link java.sql.Types}. */
    @Override
    public Optional<JDBCType> jdbcTypeOf(int vendorTypeCode) {
        return Optional.ofNullable(TYPE_CODES.get(vendorTypeCode));
    }

    /**
     * {@code sys}, {@code INFORMATION_SCHEMA} and {@code guest}, which SQL Server makes with the ids 4,
     * 3 and 2 in every database, and the schema of each fixed database role ({@code db_owner}, …),
     * which bears the role's name and belongs to it. {@code dbo} (id 1) holds what users make.
     */
    @Override
    public Set<String> getSystemSchemas(Connection connection) throws SQLException {
        return SystemSchemas.read(connection, """
                SELECT s.name FROM sys.schemas s
                LEFT JOIN sys.database_principals p ON p.principal_id = s.principal_id
                WHERE s.schema_id IN (2, 3, 4) OR (p.is_fixed_role = 1 AND p.name = s.name)
                """);
    }

    @Override
    public Optional<List<SchemaReference>> getAllSchemas(Connection connection, String catalog)
            throws SQLException {
        String sql = """
                SELECT s.name, DB_NAME() AS catalog_name
                FROM sys.schemas s
                """ + (scope == MetadataScope.USER
                ? "WHERE EXISTS (SELECT 1 FROM sys.objects o WHERE o.schema_id = s.schema_id)\n"
                : "") + "ORDER BY s.name";
        List<SchemaReference> schemas = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                schemas.add(new SchemaReference(Optional.of(new CatalogReference(rs.getString("catalog_name"))),
                        rs.getString("name")));
            }
        }
        return Optional.of(List.copyOf(schemas));
    }

    @Override
    public Optional<List<org.eclipse.daanse.sql.jdbc.api.schema.ObjectPrivilege>> getAllObjectPrivileges(
            Connection connection, String catalog, String schema) throws SQLException {
        String sql = """
                SELECT o.name AS object_name,
                        CASE WHEN o.type IN ('P', 'PC', 'X') THEN 'PROCEDURE'
                            WHEN o.type = 'SO' THEN 'SEQUENCE' ELSE 'FUNCTION' END AS object_kind,
                        USER_NAME(p.grantor_principal_id) AS grantor, pp.name AS grantee,
                        p.permission_name, p.state_desc
                FROM sys.database_permissions p
                JOIN sys.objects o ON o.object_id = p.major_id
                JOIN sys.database_principals pp ON pp.principal_id = p.grantee_principal_id
                WHERE p.class = 1 AND p.minor_id = 0 AND o.schema_id = SCHEMA_ID(?)
                    AND o.type IN ('P', 'PC', 'X', 'FN', 'IF', 'TF', 'FS', 'FT', 'SO')
                ORDER BY o.name, p.permission_name, pp.name
                """;
        String schemaName = resolveSchema(schema, connection);
        List<org.eclipse.daanse.sql.jdbc.api.schema.ObjectPrivilege> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String permission = rs.getString("permission_name");
                    String state = rs.getString("state_desc");
                    result.add(new org.eclipse.daanse.sql.jdbc.record.schema.ObjectPrivilegeRecord(
                            rs.getString("object_kind"), Optional.empty(), Optional.of(schemaName),
                            rs.getString("object_name"), Optional.ofNullable(rs.getString("grantor")),
                            rs.getString("grantee"),
                            "DENY".equalsIgnoreCase(state) ? "DENY " + permission : permission,
                            Optional.of("GRANT_WITH_GRANT_OPTION".equalsIgnoreCase(state) ? "YES" : "NO")));
                }
            }
        }
        return Optional.of(List.copyOf(result));
    }

    /** The language of a routine whose module holds its text; a CLR routine has none. */
    private static final String TSQL = "tsql";

    /** The comments of the tables, views and their columns in the schemas a pattern matches. */
    private static final String OBJECT_COMMENTS_SQL = """
            SELECT s.name AS schema_name, o.name AS object_name, c.name AS column_name,
                    CAST(ep.value AS nvarchar(max)) AS comment
            FROM sys.extended_properties ep
            JOIN sys.all_objects o ON o.object_id = ep.major_id
            JOIN sys.schemas s ON s.schema_id = o.schema_id
            LEFT JOIN sys.all_columns c ON c.object_id = ep.major_id AND c.column_id = ep.minor_id
            WHERE ep.class = 1 AND ep.name = N'MS_Description' AND (? IS NULL OR s.name LIKE ? ESCAPE '\\')
            """;

    /** The tables and views as the JDBC driver reports them, each with its comment. */
    @Override
    public Optional<List<TableDefinition>> getAllTableDefinitions(Connection connection, String catalog,
            String schemaPattern, String tableNamePattern, String[] types) throws SQLException {
        return Optional.of(DriverMetadata.tables(connection, catalog, schemaPattern, tableNamePattern, types,
                objectComments(connection, schemaPattern)));
    }

    /** The columns as the JDBC driver reports them, each with its comment. */
    @Override
    public Optional<List<ColumnDefinition>> getAllColumnDefinitions(Connection connection, String catalog,
            String schemaPattern, String tableNamePattern, String columnNamePattern) throws SQLException {
        return Optional.of(DriverMetadata.columns(connection, this, catalog, schemaPattern, tableNamePattern,
                columnNamePattern, objectComments(connection, schemaPattern)));
    }

    /**
     * The comments ({@code MS_Description}) of the tables, views and their columns in the schemas
     * {@code schemaPattern} matches, all schemas for {@code null}; a table's own comment has no
     * column.
     */
    private static DriverMetadata.Comments objectComments(Connection connection, String schemaPattern)
            throws SQLException {
        Map<CommentKey, String> comments = new HashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(OBJECT_COMMENTS_SQL)) {
            ps.setString(1, schemaPattern);
            ps.setString(2, schemaPattern);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    comments.put(new CommentKey(rs.getString("schema_name"), rs.getString("object_name"),
                            rs.getString("column_name")), rs.getString("comment"));
                }
            }
        }
        return (schema, table, column) -> comments.get(new CommentKey(schema, table, column));
    }

    /** A commented table, view or column: its schema, the object's name and the column's, or none. */
    private record CommentKey(String schema, String object, String column) {
    }


    @Override
    public List<Trigger> getAllTriggers(Connection connection, String catalog, String schema) throws SQLException {
        String sql = """
                SELECT t.name AS trigger_name, OBJECT_SCHEMA_NAME(t.parent_id) AS schema_name,
                        OBJECT_NAME(t.parent_id) AS table_name, t.is_instead_of_trigger, m.definition
                FROM sys.triggers t JOIN sys.sql_modules m ON m.object_id = t.object_id
                WHERE t.parent_id > 0 AND OBJECT_SCHEMA_NAME(t.parent_id) = ?
                ORDER BY OBJECT_NAME(t.parent_id), t.name
                """;
        String schemaName = resolveSchema(schema, connection);
        List<Trigger> triggers = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    triggers.add(readTrigger(rs, schemaName));
                }
            }
        }
        return List.copyOf(triggers);
    }


    @Override
    public List<Trigger> getTriggers(Connection connection, String catalog, String schema, String tableName)
            throws SQLException {
        String sql = """
                SELECT t.name AS trigger_name, OBJECT_SCHEMA_NAME(t.parent_id) AS schema_name,
                        OBJECT_NAME(t.parent_id) AS table_name, t.is_instead_of_trigger, m.definition
                FROM sys.triggers t JOIN sys.sql_modules m ON m.object_id = t.object_id
                WHERE t.parent_id > 0 AND OBJECT_SCHEMA_NAME(t.parent_id) = ?
                    AND OBJECT_NAME(t.parent_id) = ?
                ORDER BY t.name
                """;
        String schemaName = resolveSchema(schema, connection);
        List<Trigger> triggers = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            ps.setString(2, tableName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    triggers.add(readTrigger(rs, schemaName));
                }
            }
        }
        return List.copyOf(triggers);
    }


    @Override
    public List<Sequence> getAllSequences(Connection connection, String catalog, String schema) throws SQLException {
        String sql = """
                SELECT s.name AS sequence_name, SCHEMA_NAME(s.schema_id) AS schema_name,
                        CAST(s.start_value AS BIGINT) AS start_value, CAST(s.increment AS BIGINT) AS increment,
                        CAST(s.minimum_value AS BIGINT) AS minimum_value, CAST(s.maximum_value AS BIGINT) AS maximum_value,
                        s.is_cycling, CAST(s.current_value AS BIGINT) AS current_value,
                        TYPE_NAME(s.system_type_id) AS data_type
                FROM sys.sequences s WHERE s.schema_id = SCHEMA_ID(?)
                ORDER BY s.name
                """;
        String schemaName = resolveSchema(schema, connection);
        List<Sequence> sequences = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString("sequence_name");
                    long startValue = rs.getLong("start_value");
                    long increment = rs.getLong("increment");
                    long minValue = rs.getLong("minimum_value");
                    Optional<Long> oMinValue = rs.wasNull() ? Optional.empty() : Optional.of(minValue);
                    long maxValue = rs.getLong("maximum_value");
                    Optional<Long> oMaxValue = rs.wasNull() ? Optional.empty() : Optional.of(maxValue);
                    boolean cycle = rs.getBoolean("is_cycling");
                    long currentValue = rs.getLong("current_value");
                    Optional<Long> oCurrentValue = rs.wasNull() ? Optional.empty() : Optional.of(currentValue);
                    String dataType = rs.getString("data_type");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));

                    sequences.add(new SequenceRecord(new SequenceReference(oSchema, name), startValue, increment,
                            oMinValue, oMaxValue, cycle, oCurrentValue, Optional.ofNullable(dataType)));
                }
            }
        }
        return List.copyOf(sequences);
    }


    @Override
    public List<Synonym> getAllSynonyms(Connection connection, String catalog, String schema) throws SQLException {
        // base_object_name is the target as written in CREATE SYNONYM, up to
        // [server].[database].[schema].[object]; PARSENAME splits it and strips brackets.
        // The target type is only looked up for objects in the current database —
        // sys.objects knows nothing about other databases or linked servers.
        String sql = """
                SELECT s.name AS synonym_name,
                        PARSENAME(s.base_object_name, 4) AS server_name,
                        PARSENAME(s.base_object_name, 3) AS database_name,
                        PARSENAME(s.base_object_name, 2) AS target_schema,
                        PARSENAME(s.base_object_name, 1) AS target_name,
                        CASE WHEN PARSENAME(s.base_object_name, 4) IS NULL
                                AND (PARSENAME(s.base_object_name, 3) IS NULL
                                    OR PARSENAME(s.base_object_name, 3) = DB_NAME())
                            THEN o.type_desc END AS target_type
                FROM sys.synonyms s
                LEFT JOIN sys.objects o ON o.object_id = OBJECT_ID(s.base_object_name)
                WHERE s.schema_id = SCHEMA_ID(?)
                ORDER BY s.name
                """;
        String schemaName = resolveSchema(schema, connection);
        List<Synonym> synonyms = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString("synonym_name");
                    String databaseName = rs.getString("database_name");
                    String targetSchema = rs.getString("target_schema");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                    Optional<CatalogReference> oTargetCatalog = databaseName == null ? Optional.empty()
                            : Optional.of(new CatalogReference(databaseName));
                    Optional<SchemaReference> oTargetSchema = targetSchema == null ? Optional.empty()
                            : Optional.of(new SchemaReference(oTargetCatalog, targetSchema));

                    synonyms.add(new SynonymRecord(new SynonymReference(oSchema, name), oTargetSchema,
                            rs.getString("target_name"), Optional.ofNullable(rs.getString("server_name")), false,
                            Optional.ofNullable(rs.getString("target_type"))));
                }
            }
        }
        return List.copyOf(synonyms);
    }


    @Override
    public List<Partition> getAllPartitions(Connection connection, String catalog, String schema) throws SQLException {
        // SQL Server partitioning is always RANGE; sys.partitions has one row per
        // (table, index, partition_number). Restricting index_id IN (0, 1) gives one
        // row
        // per partition (heap or clustered) and avoids duplicates from nonclustered
        // indexes.
        // sys.partition_range_values supplies the boundary value at boundary_id =
        // partition_number.
        String sql = """
                SELECT OBJECT_NAME(p.object_id) AS table_name,
                        p.partition_number,
                        p.rows AS row_count,
                        prv.value AS boundary_value,
                        (SELECT TOP 1 col.name
                        FROM sys.index_columns ic
                        JOIN sys.columns col ON col.object_id = ic.object_id AND col.column_id = ic.column_id
                        WHERE ic.object_id = p.object_id AND ic.index_id = p.index_id AND ic.partition_ordinal > 0
                        ) AS partition_column
                FROM sys.partitions p
                JOIN sys.tables t ON t.object_id = p.object_id
                JOIN sys.indexes i ON i.object_id = p.object_id AND i.index_id = p.index_id
                JOIN sys.partition_schemes ps ON ps.data_space_id = i.data_space_id
                JOIN sys.partition_functions pf ON pf.function_id = ps.function_id
                LEFT JOIN sys.partition_range_values prv
                    ON prv.function_id = pf.function_id AND prv.boundary_id = p.partition_number
                WHERE SCHEMA_NAME(t.schema_id) = ? AND i.index_id IN (0, 1)
                ORDER BY OBJECT_NAME(p.object_id), p.partition_number
                """;
        String schemaName = resolveSchema(schema, connection);
        List<Partition> partitions = new ArrayList<>();
        Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String tableName = rs.getString("table_name");
                    int partitionNumber = rs.getInt("partition_number");
                    long rowCount = rs.getLong("row_count");
                    Optional<Long> oRowCount = rs.wasNull() ? Optional.empty() : Optional.of(rowCount);
                    Object boundary = rs.getObject("boundary_value");
                    String column = rs.getString("partition_column");

                    TableReference tableRef = new TableReference(oSchema, tableName);
                    partitions.add(new PartitionRecord("p" + partitionNumber, tableRef, Optional.of(partitionNumber),
                            PartitionMethod.RANGE, column == null ? Optional.empty() : Optional.of(column),
                            boundary == null ? Optional.empty() : Optional.of(boundary.toString()), oRowCount,
                            Optional.empty(), Optional.empty(), Optional.empty()));
                }
            }
        } catch (SQLException e) {
            PassedOver.warn(LOGGER, "partitions", schemaName, "the partitions of its tables", e);
            return List.of();
        }
        return List.copyOf(partitions);
    }


    @Override
    public List<CheckConstraint> getAllCheckConstraints(Connection connection, String catalog, String schema)
            throws SQLException {
        String sql = """
                SELECT cc.name AS constraint_name, OBJECT_NAME(cc.parent_object_id) AS table_name, cc.definition
                FROM sys.check_constraints cc
                WHERE OBJECT_SCHEMA_NAME(cc.parent_object_id) = ?
                ORDER BY OBJECT_NAME(cc.parent_object_id), cc.name
                """;
        String schemaName = resolveSchema(schema, connection);
        List<CheckConstraint> constraints = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String constraintName = rs.getString("constraint_name");
                    String tableName = rs.getString("table_name");
                    String definition = rs.getString("definition");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                    TableReference tableRef = new TableReference(oSchema, tableName);

                    constraints.add(new CheckConstraintRecord(constraintName, tableRef, definition));
                }
            }
        }
        return List.copyOf(constraints);
    }


    @Override
    public List<CheckConstraint> getCheckConstraints(Connection connection, String catalog, String schema,
            String tableName) throws SQLException {
        String sql = """
                SELECT cc.name AS constraint_name, OBJECT_NAME(cc.parent_object_id) AS table_name, cc.definition
                FROM sys.check_constraints cc
                WHERE OBJECT_SCHEMA_NAME(cc.parent_object_id) = ?
                    AND OBJECT_NAME(cc.parent_object_id) = ?
                ORDER BY cc.name
                """;
        String schemaName = resolveSchema(schema, connection);
        List<CheckConstraint> constraints = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            ps.setString(2, tableName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String constraintName = rs.getString("constraint_name");
                    String definition = rs.getString("definition");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                    TableReference tableRef = new TableReference(oSchema, tableName);

                    constraints.add(new CheckConstraintRecord(constraintName, tableRef, definition));
                }
            }
        }
        return List.copyOf(constraints);
    }


    @Override
    public List<UniqueConstraint> getAllUniqueConstraints(Connection connection, String catalog, String schema)
            throws SQLException {
        String sql = """
                SELECT i.name AS constraint_name, OBJECT_NAME(i.object_id) AS table_name,
                        c.name AS column_name, ic.key_ordinal
                FROM sys.indexes i
                JOIN sys.index_columns ic ON ic.object_id = i.object_id AND ic.index_id = i.index_id
                JOIN sys.columns c ON c.object_id = ic.object_id AND c.column_id = ic.column_id
                WHERE i.is_unique_constraint = 1 AND OBJECT_SCHEMA_NAME(i.object_id) = ?
                ORDER BY OBJECT_NAME(i.object_id), i.name, ic.key_ordinal
                """;
        return readUniqueConstraints(connection, sql, schema, null);
    }


    @Override
    public List<UniqueConstraint> getUniqueConstraints(Connection connection, String catalog, String schema,
            String tableName) throws SQLException {
        String sql = """
                SELECT i.name AS constraint_name, OBJECT_NAME(i.object_id) AS table_name,
                        c.name AS column_name, ic.key_ordinal
                FROM sys.indexes i
                JOIN sys.index_columns ic ON ic.object_id = i.object_id AND ic.index_id = i.index_id
                JOIN sys.columns c ON c.object_id = ic.object_id AND c.column_id = ic.column_id
                WHERE i.is_unique_constraint = 1 AND OBJECT_SCHEMA_NAME(i.object_id) = ?
                    AND OBJECT_NAME(i.object_id) = ?
                ORDER BY i.name, ic.key_ordinal
                """;
        return readUniqueConstraints(connection, sql, schema, tableName);
    }


    @Override
    public Optional<List<PrimaryKey>> getAllPrimaryKeys(Connection connection, String catalog, String schema)
            throws SQLException {
        String sql = """
                SELECT i.name AS constraint_name, OBJECT_NAME(i.object_id) AS table_name,
                        c.name AS column_name, ic.key_ordinal
                FROM sys.indexes i
                JOIN sys.index_columns ic ON ic.object_id = i.object_id AND ic.index_id = i.index_id
                JOIN sys.columns c ON c.object_id = ic.object_id AND c.column_id = ic.column_id
                WHERE i.is_primary_key = 1 AND OBJECT_SCHEMA_NAME(i.object_id) = ?
                ORDER BY OBJECT_NAME(i.object_id), ic.key_ordinal
                """;
        String schemaName = resolveSchema(schema, connection);
        Map<String, PkBuilder> pkMap = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String constraintName = rs.getString("constraint_name");
                    String tableName = rs.getString("table_name");
                    String columnName = rs.getString("column_name");

                    String key = tableName + "." + constraintName;
                    pkMap.computeIfAbsent(key, k -> new PkBuilder(tableName, constraintName, schemaName))
                            .addColumn(columnName);
                }
            }
        }
        List<PrimaryKey> result = new ArrayList<>();
        for (PkBuilder builder : pkMap.values()) {
            result.add(builder.build());
        }
        return Optional.of(List.copyOf(result));
    }


    @Override
    public Optional<List<ImportedKey>> getAllImportedKeys(Connection connection, String catalog, String schema)
            throws SQLException {
        String sql = """
                SELECT fk.name AS fk_name, OBJECT_NAME(fk.parent_object_id) AS fk_table,
                        fk_col.name AS fk_column, OBJECT_NAME(fk.referenced_object_id) AS pk_table,
                        OBJECT_SCHEMA_NAME(fk.referenced_object_id) AS pk_schema,
                        OBJECT_SCHEMA_NAME(fk.parent_object_id) AS fk_schema,
                        pk_col.name AS pk_column, fkc.constraint_column_id AS key_seq,
                        fk.delete_referential_action_desc AS delete_rule,
                        fk.update_referential_action_desc AS update_rule
                FROM sys.foreign_keys fk
                JOIN sys.foreign_key_columns fkc ON fkc.constraint_object_id = fk.object_id
                JOIN sys.columns fk_col ON fk_col.object_id = fkc.parent_object_id AND fk_col.column_id = fkc.parent_column_id
                JOIN sys.columns pk_col ON pk_col.object_id = fkc.referenced_object_id AND pk_col.column_id = fkc.referenced_column_id
                WHERE OBJECT_SCHEMA_NAME(fk.parent_object_id) = ?
                ORDER BY OBJECT_NAME(fk.parent_object_id), fk.name, fkc.constraint_column_id
                """;
        String schemaName = resolveSchema(schema, connection);
        List<ImportedKey> importedKeys = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    importedKeys.add(readImportedKey(rs));
                }
            }
        }
        return Optional.of(List.copyOf(importedKeys));
    }


    @Override
    public Optional<List<ImportedKey>> getAllExportedKeys(Connection connection, String catalog, String schema)
            throws SQLException {
        // Symmetric to getAllImportedKeys: filter by the schema of the REFERENCED
        // table.
        String sql = """
                SELECT fk.name AS fk_name, OBJECT_NAME(fk.parent_object_id) AS fk_table,
                        fk_col.name AS fk_column, OBJECT_NAME(fk.referenced_object_id) AS pk_table,
                        OBJECT_SCHEMA_NAME(fk.referenced_object_id) AS pk_schema,
                        OBJECT_SCHEMA_NAME(fk.parent_object_id) AS fk_schema,
                        pk_col.name AS pk_column, fkc.constraint_column_id AS key_seq,
                        fk.delete_referential_action_desc AS delete_rule,
                        fk.update_referential_action_desc AS update_rule
                FROM sys.foreign_keys fk
                JOIN sys.foreign_key_columns fkc ON fkc.constraint_object_id = fk.object_id
                JOIN sys.columns fk_col ON fk_col.object_id = fkc.parent_object_id AND fk_col.column_id = fkc.parent_column_id
                JOIN sys.columns pk_col ON pk_col.object_id = fkc.referenced_object_id AND pk_col.column_id = fkc.referenced_column_id
                WHERE OBJECT_SCHEMA_NAME(fk.referenced_object_id) = ?
                ORDER BY OBJECT_NAME(fk.referenced_object_id), fk.name, fkc.constraint_column_id
                """;
        String schemaName = resolveSchema(schema, connection);
        List<ImportedKey> exportedKeys = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    exportedKeys.add(readImportedKey(rs));
                }
            }
        }
        return Optional.of(List.copyOf(exportedKeys));
    }


    /** The indexes of a schema; a filtered index with its condition as SQL Server keeps it. */
    @Override
    public Optional<List<IndexInfo>> getAllIndexInfo(Connection connection, String catalog, String schema)
            throws SQLException {
        String sql = """
                SELECT i.name AS index_name, i.type_desc AS index_type, i.is_unique,
                        OBJECT_NAME(i.object_id) AS table_name, c.name AS column_name,
                        ic.key_ordinal, ic.is_descending_key, i.filter_definition
                FROM sys.indexes i
                JOIN sys.index_columns ic ON ic.object_id = i.object_id AND ic.index_id = i.index_id
                JOIN sys.columns c ON c.object_id = ic.object_id AND c.column_id = ic.column_id
                WHERE OBJECT_SCHEMA_NAME(i.object_id) = ? AND i.type > 0
                    AND i.is_primary_key = 0 AND i.is_unique_constraint = 0
                ORDER BY OBJECT_NAME(i.object_id), i.name, ic.key_ordinal
                """;
        String schemaName = resolveSchema(schema, connection);
        Map<String, List<IndexInfoItem>> tableIndexes = new LinkedHashMap<>();
        Map<String, TableReference> tableRefs = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String tableName = rs.getString("table_name");
                    String indexName = rs.getString("index_name");
                    String indexType = rs.getString("index_type");
                    boolean isUnique = rs.getBoolean("is_unique");
                    String columnName = rs.getString("column_name");
                    int ordinalPosition = rs.getInt("key_ordinal");
                    boolean isDescending = rs.getBoolean("is_descending_key");
                    String filterDefinition = rs.getString("filter_definition");

                    IndexInfoItem.IndexType mappedType = mapMssqlIndexType(indexType);

                    TableReference tableRef = tableRefs.computeIfAbsent(tableName, k -> {
                        Optional<SchemaReference> oSchema = Optional
                                .of(new SchemaReference(Optional.empty(), schemaName));
                        return new TableReference(oSchema, k);
                    });

                    Optional<ColumnReference> colRef = Optional.ofNullable(columnName)
                            .map(cn -> new ColumnReference(Optional.of(tableRef), cn));

                    IndexInfoItem item = new IndexInfoItemRecord(Optional.ofNullable(indexName), mappedType, colRef,
                            ordinalPosition, Optional.of(!isDescending), 0L, 0L, Optional.ofNullable(filterDefinition),
                            isUnique);

                    tableIndexes.computeIfAbsent(tableName, k -> new ArrayList<>()).add(item);
                }
            }
        }
        List<IndexInfo> result = new ArrayList<>();
        for (Map.Entry<String, List<IndexInfoItem>> entry : tableIndexes.entrySet()) {
            result.add(new IndexInfoRecord(tableRefs.get(entry.getKey()), List.copyOf(entry.getValue())));
        }
        return Optional.of(List.copyOf(result));
    }


    @Override
    public List<ViewDefinition> getAllViewDefinitions(Connection connection, String catalog, String schema)
            throws SQLException {
        String sql = """
                SELECT v.name AS view_name, m.definition
                FROM sys.views v JOIN sys.sql_modules m ON m.object_id = v.object_id
                WHERE OBJECT_SCHEMA_NAME(v.object_id) = ? ORDER BY v.name
                """;
        String schemaName = resolveSchema(schema, connection);
        List<ViewDefinition> views = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String viewName = rs.getString("view_name");
                    String definition = rs.getString("definition");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                    TableReference viewRef = new TableReference(oSchema, viewName, "VIEW");

                    views.add(new ViewDefinitionRecord(viewRef, Optional.ofNullable(definition),
                            Optional.ofNullable(definition)));
                }
            }
        }
        return List.copyOf(views);
    }


    @Override
    public List<Procedure> getAllProcedures(Connection connection, String catalog, String schema) throws SQLException {
        String schemaName = resolveSchema(schema, connection);
        Map<String, List<ProcedureColumn>> paramMap = loadMssqlProcedureColumns(connection, schemaName);

        String sql = """
                SELECT p.name AS routine_name, OBJECT_SCHEMA_NAME(p.object_id) AS schema_name,
                        m.definition AS body, p.modify_date, CAST(ep.value AS nvarchar(max)) AS remarks
                FROM sys.procedures p
                LEFT JOIN sys.sql_modules m ON m.object_id = p.object_id
                LEFT JOIN sys.extended_properties ep ON ep.class = 1 AND ep.major_id = p.object_id
                        AND ep.minor_id = 0 AND ep.name = N'MS_Description'
                WHERE OBJECT_SCHEMA_NAME(p.object_id) = ?
                ORDER BY p.name
                """;
        List<Procedure> procedures = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String routineName = rs.getString("routine_name");
                    String body = rs.getString("body");
                    Timestamp modifyDate = rs.getTimestamp("modify_date");
                    String remarks = rs.getString("remarks");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                    List<ProcedureColumn> cols = paramMap.getOrDefault(routineName, List.of());

                    // sys.sql_modules.definition contains the full CREATE statement as stored,
                    // which is suitable as both body and fullDefinition.
                    Optional<String> bodyOpt = Optional.ofNullable(body);
                    Optional<Instant> lastMod = modifyDate == null ? Optional.empty()
                            : Optional.of(modifyDate.toInstant());
                    procedures.add(new ProcedureRecord(new ProcedureReference(oSchema, routineName),
                            Procedure.ProcedureType.NO_RESULT, Optional.ofNullable(remarks), cols, bodyOpt, bodyOpt,
                            lastMod, bodyOpt.map(b -> TSQL)));
                }
            }
        }
        return List.copyOf(procedures);
    }


    @Override
    public List<Function> getAllFunctions(Connection connection, String catalog, String schema) throws SQLException {
        String schemaName = resolveSchema(schema, connection);
        Map<String, List<FunctionColumn>> paramMap = loadMssqlFunctionColumns(connection, schemaName);

        String sql = """
                SELECT o.name AS routine_name, o.type_desc, m.definition AS body, o.modify_date,
                        CAST(ep.value AS nvarchar(max)) AS remarks
                FROM sys.objects o
                LEFT JOIN sys.sql_modules m ON m.object_id = o.object_id
                LEFT JOIN sys.extended_properties ep ON ep.class = 1 AND ep.major_id = o.object_id
                        AND ep.minor_id = 0 AND ep.name = N'MS_Description'
                WHERE o.type IN ('FN', 'IF', 'TF') AND OBJECT_SCHEMA_NAME(o.object_id) = ?
                ORDER BY o.name
                """;
        List<Function> functions = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String routineName = rs.getString("routine_name");
                    String typeDesc = rs.getString("type_desc");
                    String body = rs.getString("body");
                    Timestamp modifyDate = rs.getTimestamp("modify_date");
                    String remarks = rs.getString("remarks");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                    List<FunctionColumn> cols = paramMap.getOrDefault(routineName, List.of());

                    Function.FunctionType funcType = "TABLE_VALUED_FUNCTION".equalsIgnoreCase(typeDesc)
                            || "INLINE_TABLE_VALUED_FUNCTION".equalsIgnoreCase(typeDesc)
                                    ? Function.FunctionType.RETURNS_TABLE
                                    : Function.FunctionType.NO_TABLE;

                    Optional<String> bodyOpt = Optional.ofNullable(body);
                    Optional<Instant> lastMod = modifyDate == null ? Optional.empty()
                            : Optional.of(modifyDate.toInstant());
                    functions.add(new FunctionRecord(new FunctionReference(oSchema, routineName), funcType,
                            Optional.ofNullable(remarks), cols, bodyOpt, bodyOpt, lastMod, bodyOpt.map(b -> TSQL)));
                }
            }
        }
        return List.copyOf(functions);
    }


    private Map<String, List<ProcedureColumn>> loadMssqlProcedureColumns(Connection connection, String schemaName)
            throws SQLException {
        String sql = """
                SELECT OBJECT_NAME(p.object_id) AS routine_name, p.name AS param_name,
                        p.is_output, TYPE_NAME(p.system_type_id) AS data_type,
                        p.parameter_id, p.precision, p.scale, CAST(ep.value AS nvarchar(max)) AS remarks
                FROM sys.parameters p
                JOIN sys.procedures pr ON pr.object_id = p.object_id
                LEFT JOIN sys.extended_properties ep ON ep.class = 2 AND ep.major_id = p.object_id
                        AND ep.minor_id = p.parameter_id AND ep.name = N'MS_Description'
                WHERE OBJECT_SCHEMA_NAME(p.object_id) = ? AND p.parameter_id > 0
                ORDER BY OBJECT_NAME(p.object_id), p.parameter_id
                """;
        Map<String, List<ProcedureColumn>> result = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String routineName = rs.getString("routine_name");
                    String paramName = rs.getString("param_name");
                    boolean isOutput = rs.getBoolean("is_output");
                    String dataType = rs.getString("data_type");
                    int paramId = rs.getInt("parameter_id");
                    int precision = rs.getInt("precision");
                    boolean precisionNull = rs.wasNull();
                    int scale = rs.getInt("scale");
                    boolean scaleNull = rs.wasNull();

                    // MSSQL param names start with @
                    String cleanName = paramName != null && paramName.startsWith("@") ? paramName.substring(1)
                            : (paramName != null ? paramName : "");

                    ProcedureColumn.ColumnType colType = isOutput ? ProcedureColumn.ColumnType.OUT
                            : ProcedureColumn.ColumnType.IN;
                    JDBCType jdbcType = mapMssqlJdbcType(dataType);

                    ProcedureColumn col = new ProcedureColumnRecord(cleanName, colType, jdbcType,
                            dataType != null ? dataType : "",
                            precisionNull ? OptionalInt.empty() : OptionalInt.of(precision),
                            scaleNull ? OptionalInt.empty() : OptionalInt.of(scale), OptionalInt.of(10),
                            ProcedureColumn.Nullability.UNKNOWN, Optional.ofNullable(rs.getString("remarks")),
                            Optional.empty(), paramId);

                    result.computeIfAbsent(routineName, k -> new ArrayList<>()).add(col);
                }
            }
        }
        return result;
    }


    private Map<String, List<FunctionColumn>> loadMssqlFunctionColumns(Connection connection, String schemaName)
            throws SQLException {
        String sql = """
                SELECT OBJECT_NAME(p.object_id) AS routine_name, p.name AS param_name,
                        p.is_output, TYPE_NAME(p.system_type_id) AS data_type,
                        p.parameter_id, p.precision, p.scale, CAST(ep.value AS nvarchar(max)) AS remarks
                FROM sys.parameters p
                JOIN sys.objects o ON o.object_id = p.object_id
                LEFT JOIN sys.extended_properties ep ON ep.class = 2 AND ep.major_id = p.object_id
                        AND ep.minor_id = p.parameter_id AND ep.name = N'MS_Description'
                WHERE o.type IN ('FN', 'IF', 'TF') AND OBJECT_SCHEMA_NAME(p.object_id) = ?
                        AND p.parameter_id > 0
                ORDER BY OBJECT_NAME(p.object_id), p.parameter_id
                """;
        Map<String, List<FunctionColumn>> result = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String routineName = rs.getString("routine_name");
                    String paramName = rs.getString("param_name");
                    boolean isOutput = rs.getBoolean("is_output");
                    String dataType = rs.getString("data_type");
                    int paramId = rs.getInt("parameter_id");
                    int precision = rs.getInt("precision");
                    boolean precisionNull = rs.wasNull();
                    int scale = rs.getInt("scale");
                    boolean scaleNull = rs.wasNull();

                    String cleanName = paramName != null && paramName.startsWith("@") ? paramName.substring(1)
                            : (paramName != null ? paramName : "");

                    FunctionColumn.ColumnType colType = isOutput ? FunctionColumn.ColumnType.OUT
                            : FunctionColumn.ColumnType.IN;
                    JDBCType jdbcType = mapMssqlJdbcType(dataType);

                    FunctionColumn col = new FunctionColumnRecord(cleanName, colType, jdbcType,
                            dataType != null ? dataType : "",
                            precisionNull ? OptionalInt.empty() : OptionalInt.of(precision),
                            scaleNull ? OptionalInt.empty() : OptionalInt.of(scale), OptionalInt.of(10),
                            FunctionColumn.Nullability.UNKNOWN, Optional.ofNullable(rs.getString("remarks")),
                            OptionalInt.empty(), paramId);

                    result.computeIfAbsent(routineName, k -> new ArrayList<>()).add(col);
                }
            }
        }
        return result;
    }


    private static JDBCType mapMssqlJdbcType(String dataType) {
        if (dataType == null) {
            return JDBCType.OTHER;
        }
        return switch (dataType.toLowerCase()) {
        case "int" -> JDBCType.INTEGER;
        case "bigint" -> JDBCType.BIGINT;
        case "smallint" -> JDBCType.SMALLINT;
        case "tinyint" -> JDBCType.TINYINT;
        case "bit" -> JDBCType.BIT;
        case "decimal", "numeric" -> JDBCType.DECIMAL;
        case "float" -> JDBCType.DOUBLE;
        case "real" -> JDBCType.REAL;
        case "money", "smallmoney" -> JDBCType.DECIMAL;
        case "char", "nchar" -> JDBCType.CHAR;
        case "varchar", "nvarchar" -> JDBCType.VARCHAR;
        case "text", "ntext" -> JDBCType.VARCHAR;
        case "date" -> JDBCType.DATE;
        case "time" -> JDBCType.TIME;
        case "datetime", "datetime2", "smalldatetime" -> JDBCType.TIMESTAMP;
        case "datetimeoffset" -> JDBCType.TIMESTAMP_WITH_TIMEZONE;
        case "binary" -> JDBCType.BINARY;
        case "varbinary" -> JDBCType.VARBINARY;
        case "image" -> JDBCType.LONGVARBINARY;
        case "uniqueidentifier" -> JDBCType.CHAR;
        case "xml" -> JDBCType.SQLXML;
        default -> JDBCType.OTHER;
        };
    }


    private Trigger readTrigger(ResultSet rs, String schemaName) throws SQLException {
        String triggerName = rs.getString("trigger_name");
        String tableName = rs.getString("table_name");
        boolean isInsteadOf = rs.getBoolean("is_instead_of_trigger");
        String definition = rs.getString("definition");

        Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
        TableReference tableRef = new TableReference(oSchema, tableName);

        TriggerTiming timing = isInsteadOf ? TriggerTiming.INSTEAD_OF : TriggerTiming.AFTER;
        TriggerEvent event = TriggerEvent.INSERT;

        return new TriggerRecord(new TriggerReference(tableRef, triggerName), timing, event,
                Optional.ofNullable(definition), Optional.ofNullable(definition), Optional.empty());
    }


    /** A foreign key row; each side in its own schema, so a key across schemas points at the right table. */
    private ImportedKey readImportedKey(ResultSet rs) throws SQLException {
        String fkName = rs.getString("fk_name");
        String fkTable = rs.getString("fk_table");
        String fkColumn = rs.getString("fk_column");
        String pkTable = rs.getString("pk_table");
        String pkColumn = rs.getString("pk_column");
        int keySeq = rs.getInt("key_seq");
        String deleteRule = rs.getString("delete_rule");
        String updateRule = rs.getString("update_rule");

        // FK side
        Optional<SchemaReference> fkSchemaRef = Optional.of(new SchemaReference(Optional.empty(),
                rs.getString("fk_schema")));
        TableReference fkTableRef = new TableReference(fkSchemaRef, fkTable);
        ColumnReference fkColRef = new ColumnReference(Optional.of(fkTableRef), fkColumn);

        // PK side
        Optional<SchemaReference> pkSchemaRef = Optional.of(new SchemaReference(Optional.empty(),
                rs.getString("pk_schema")));
        TableReference pkTableRef = new TableReference(pkSchemaRef, pkTable);
        ColumnReference pkColRef = new ColumnReference(Optional.of(pkTableRef), pkColumn);

        return new ImportedKeyRecord(pkColRef, fkColRef, fkName, keySeq, mapReferentialAction(updateRule),
                mapReferentialAction(deleteRule), Optional.empty(), ImportedKey.Deferrability.NOT_DEFERRABLE);
    }


    private List<UniqueConstraint> readUniqueConstraints(Connection connection, String sql, String schema,
            String tableName) throws SQLException {
        String schemaName = resolveSchema(schema, connection);
        Map<String, UcBuilder> ucMap = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            if (tableName != null) {
                ps.setString(2, tableName);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String constraintName = rs.getString("constraint_name");
                    String table = rs.getString("table_name");
                    String columnName = rs.getString("column_name");

                    String key = table + "." + constraintName;
                    ucMap.computeIfAbsent(key, k -> new UcBuilder(table, constraintName, schemaName))
                            .addColumn(columnName);
                }
            }
        }
        List<UniqueConstraint> result = new ArrayList<>();
        for (UcBuilder builder : ucMap.values()) {
            result.add(builder.build());
        }
        return List.copyOf(result);
    }


    private String resolveSchema(String schema, Connection connection) throws SQLException {
        if (schema != null) {
            return schema;
        }
        return connection.getSchema() != null ? connection.getSchema() : "dbo";
    }


    private static ImportedKey.ReferentialAction mapReferentialAction(String action) {
        if (action == null) {
            return ImportedKey.ReferentialAction.NO_ACTION;
        }
        return switch (action.toUpperCase()) {
        case "CASCADE" -> ImportedKey.ReferentialAction.CASCADE;
        case "SET_NULL" -> ImportedKey.ReferentialAction.SET_NULL;
        case "SET_DEFAULT" -> ImportedKey.ReferentialAction.SET_DEFAULT;
        case "NO_ACTION" -> ImportedKey.ReferentialAction.NO_ACTION;
        default -> ImportedKey.ReferentialAction.NO_ACTION;
        };
    }


    private static IndexInfoItem.IndexType mapMssqlIndexType(String typeDesc) {
        if (typeDesc == null) {
            return IndexInfoItem.IndexType.TABLE_INDEX_OTHER;
        }
        return switch (typeDesc.toUpperCase()) {
        case "CLUSTERED" -> IndexInfoItem.IndexType.TABLE_INDEX_CLUSTERED;
        case "HEAP" -> IndexInfoItem.IndexType.TABLE_INDEX_STATISTIC;
        default -> IndexInfoItem.IndexType.TABLE_INDEX_OTHER;
        };
    }


    @Override
    public List<UserDefinedType> getAllUserDefinedTypes(Connection connection, String catalog, String schema)
            throws SQLException {
        String schemaName = resolveSchema(schema, connection);
        String sql = """
                SELECT t.name AS type_name, SCHEMA_NAME(t.schema_id) AS schema_name,
                        TYPE_NAME(t.system_type_id) AS base_type_name,
                        t.is_table_type, CAST(ep.value AS nvarchar(max)) AS remarks
                FROM sys.types t
                LEFT JOIN sys.extended_properties ep ON ep.class = 6 AND ep.major_id = t.user_type_id
                        AND ep.minor_id = 0 AND ep.name = N'MS_Description'
                WHERE t.is_user_defined = 1 AND SCHEMA_NAME(t.schema_id) = ?
                ORDER BY t.name
                """;
        List<UserDefinedType> types = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String typeName = rs.getString("type_name");
                    String baseTypeName = rs.getString("base_type_name");
                    boolean isTableType = rs.getBoolean("is_table_type");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));

                    String className = isTableType ? "TABLE_TYPE" : "ALIAS";
                    JDBCType baseType = isTableType ? JDBCType.STRUCT : mapMssqlJdbcType(baseTypeName);

                    types.add(new UserDefinedTypeRecord(new UserDefinedTypeReference(oSchema, typeName), className,
                            baseType, Optional.ofNullable(rs.getString("remarks"))));
                }
            }
        }
        return List.copyOf(types);
    }


    @Override
    public Optional<List<TablePrivilege>> getAllTablePrivileges(Connection connection, String catalog,
            String schemaPattern, String tableNamePattern) throws SQLException {
        // sys.database_permissions exposes GRANT / DENY / GRANT_WITH_GRANT_OPTION,
        // which JDBC's INFORMATION_SCHEMA-based view does not differentiate.
        // class = 1 → OBJECT, minor_id = 0 → whole table (column-level rows have
        // minor_id > 0). The grants on routines and sequences are object privileges.
        StringBuilder sql = new StringBuilder("""
                SELECT s.name AS schema_name, o.name AS table_name,
                        USER_NAME(p.grantor_principal_id) AS grantor,
                        pp.name AS grantee, p.permission_name, p.state_desc
                FROM sys.database_permissions p
                JOIN sys.objects o ON o.object_id = p.major_id
                JOIN sys.schemas s ON s.schema_id = o.schema_id
                JOIN sys.database_principals pp ON pp.principal_id = p.grantee_principal_id
                WHERE p.class = 1 AND p.minor_id = 0 AND s.name = ? AND o.type IN ('U', 'V')
                """);
        boolean hasTableFilter = tableNamePattern != null && !tableNamePattern.isBlank()
                && !"%".equals(tableNamePattern);
        if (hasTableFilter) {
            sql.append("  AND o.name LIKE ?\n");
        }
        sql.append("ORDER BY o.name, p.permission_name, pp.name");

        String schemaName = resolveSchema(schemaPattern, connection);
        List<TablePrivilege> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql.toString())) {
            ps.setString(1, schemaName);
            if (hasTableFilter) {
                ps.setString(2, tableNamePattern);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String tableName = rs.getString("table_name");
                    String grantor = rs.getString("grantor");
                    String grantee = rs.getString("grantee");
                    String permission = rs.getString("permission_name");
                    String state = rs.getString("state_desc");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                    TableReference tableRef = new TableReference(oSchema, tableName);

                    // Encode DENY / GRANT_WITH_GRANT_OPTION into privilege + isGrantable.
                    String privilege = "DENY".equalsIgnoreCase(state) ? "DENY " + permission : permission;
                    String isGrantable = "GRANT_WITH_GRANT_OPTION".equalsIgnoreCase(state) ? "YES" : "NO";

                    result.add(new TablePrivilegeRecord(tableRef, Optional.ofNullable(grantor), grantee, privilege,
                            Optional.of(isGrantable)));
                }
            }
        }
        return Optional.of(List.copyOf(result));
    }


    @Override
    public Optional<List<ColumnPrivilege>> getColumnPrivileges(Connection connection, String catalog, String schema,
            String tableName, String columnNamePattern) throws SQLException {
        // Column-level permissions in sys.database_permissions have minor_id =
        // columns.column_id.
        StringBuilder sql = new StringBuilder("""
                SELECT c.name AS column_name,
                        USER_NAME(p.grantor_principal_id) AS grantor,
                        pp.name AS grantee, p.permission_name, p.state_desc
                FROM sys.database_permissions p
                JOIN sys.objects o ON o.object_id = p.major_id
                JOIN sys.schemas s ON s.schema_id = o.schema_id
                JOIN sys.columns c ON c.object_id = p.major_id AND c.column_id = p.minor_id
                JOIN sys.database_principals pp ON pp.principal_id = p.grantee_principal_id
                WHERE p.class = 1 AND p.minor_id > 0 AND s.name = ? AND o.name = ?
                """);
        boolean hasColumnFilter = columnNamePattern != null && !columnNamePattern.isBlank()
                && !"%".equals(columnNamePattern);
        if (hasColumnFilter) {
            sql.append("  AND c.name LIKE ?\n");
        }
        sql.append("ORDER BY c.name, p.permission_name, pp.name");

        String schemaName = resolveSchema(schema, connection);
        List<ColumnPrivilege> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql.toString())) {
            ps.setString(1, schemaName);
            ps.setString(2, tableName);
            if (hasColumnFilter) {
                ps.setString(3, columnNamePattern);
            }
            try (ResultSet rs = ps.executeQuery()) {
                Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                TableReference tableRef = new TableReference(oSchema, tableName);

                while (rs.next()) {
                    String columnName = rs.getString("column_name");
                    String grantor = rs.getString("grantor");
                    String grantee = rs.getString("grantee");
                    String permission = rs.getString("permission_name");
                    String state = rs.getString("state_desc");

                    String privilege = "DENY".equalsIgnoreCase(state) ? "DENY " + permission : permission;
                    String isGrantable = "GRANT_WITH_GRANT_OPTION".equalsIgnoreCase(state) ? "YES" : "NO";

                    ColumnReference colRef = new ColumnReference(Optional.of(tableRef), columnName);
                    result.add(new ColumnPrivilegeRecord(colRef, Optional.ofNullable(grantor), grantee, privilege,
                            Optional.of(isGrantable)));
                }
            }
        }
        return Optional.of(List.copyOf(result));
    }


    @Override
    public Optional<List<PseudoColumn>> getAllPseudoColumns(Connection connection, String catalog, String schemaPattern,
            String tableNamePattern, String columnNamePattern) throws SQLException {
        // Surface MSSQL pseudo columns: rowversion/timestamp columns
        // (system_type_id=189),
        // computed columns (is_computed=1), and identity columns that behave like
        // implicit row IDs.
        StringBuilder sql = new StringBuilder("""
                SELECT s.name AS schema_name, o.name AS table_name, c.name AS column_name,
                        TYPE_NAME(c.system_type_id) AS type_name, c.max_length, c.precision, c.scale,
                        c.is_nullable, c.is_computed, c.is_rowguidcol, c.system_type_id
                FROM sys.columns c
                JOIN sys.objects o ON o.object_id = c.object_id
                JOIN sys.schemas s ON s.schema_id = o.schema_id
                WHERE (c.is_computed = 1 OR c.system_type_id = 189 OR c.is_rowguidcol = 1)
                    AND o.type = 'U'
                    AND s.name = ?
                """);
        boolean hasTableFilter = tableNamePattern != null && !tableNamePattern.isBlank()
                && !"%".equals(tableNamePattern);
        if (hasTableFilter) {
            sql.append("  AND o.name LIKE ?\n");
        }
        boolean hasColumnFilter = columnNamePattern != null && !columnNamePattern.isBlank()
                && !"%".equals(columnNamePattern);
        if (hasColumnFilter) {
            sql.append("  AND c.name LIKE ?\n");
        }
        sql.append("ORDER BY o.name, c.name");

        String schemaName = resolveSchema(schemaPattern, connection);
        List<PseudoColumn> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql.toString())) {
            int idx = 1;
            ps.setString(idx++, schemaName);
            if (hasTableFilter) {
                ps.setString(idx++, tableNamePattern);
            }
            if (hasColumnFilter) {
                ps.setString(idx++, columnNamePattern);
            }
            try (ResultSet rs = ps.executeQuery()) {
                Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                while (rs.next()) {
                    String tableName = rs.getString("table_name");
                    String columnName = rs.getString("column_name");
                    String typeName = rs.getString("type_name");
                    int maxLength = rs.getInt("max_length");
                    int precision = rs.getInt("precision");
                    int scale = rs.getInt("scale");
                    boolean nullable = rs.getBoolean("is_nullable");
                    boolean computed = rs.getBoolean("is_computed");
                    boolean rowguid = rs.getBoolean("is_rowguidcol");
                    int systemTypeId = rs.getInt("system_type_id");

                    TableReference tableRef = new TableReference(oSchema, tableName);
                    ColumnReference colRef = new ColumnReference(Optional.of(tableRef), columnName);

                    String usage = computed ? "COMPUTED"
                            : systemTypeId == 189 ? "ROWVERSION" : rowguid ? "ROWGUIDCOL" : "HIDDEN";

                    result.add(new PseudoColumnRecord(colRef, mapMssqlJdbcType(typeName),
                            OptionalInt.of(precision > 0 ? precision : maxLength), OptionalInt.of(scale),
                            OptionalInt.of(10), Optional.empty(), OptionalInt.empty(),
                            Optional.of(nullable ? "YES" : "NO"), usage));
                }
            }
        }
        return Optional.of(List.copyOf(result));
    }


    // Builder for aggregating composite primary key columns
    private static class PkBuilder {
        private final String tableName;
        private final String constraintName;
        private final String schemaName;
        private final List<String> columns = new ArrayList<>();

        PkBuilder(String tableName, String constraintName, String schemaName) {
            this.tableName = tableName;
            this.constraintName = constraintName;
            this.schemaName = schemaName;
        }

        void addColumn(String columnName) {
            columns.add(columnName);
        }

        PrimaryKey build() {
            Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
            TableReference tableRef = new TableReference(oSchema, tableName);
            List<ColumnReference> colRefs = columns.stream()
                    .map(col -> (ColumnReference) new ColumnReference(Optional.of(tableRef), col)).toList();
            return new PrimaryKeyRecord(tableRef, colRefs, Optional.of(constraintName));
        }
    }


    // Builder for aggregating composite unique constraint columns
    private static class UcBuilder {
        private final String tableName;
        private final String constraintName;
        private final String schemaName;
        private final List<String> columns = new ArrayList<>();

        UcBuilder(String tableName, String constraintName, String schemaName) {
            this.tableName = tableName;
            this.constraintName = constraintName;
            this.schemaName = schemaName;
        }

        void addColumn(String columnName) {
            columns.add(columnName);
        }

        UniqueConstraint build() {
            Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
            TableReference tableRef = new TableReference(oSchema, tableName);
            List<ColumnReference> colRefs = columns.stream()
                    .map(col -> (ColumnReference) new ColumnReference(Optional.of(tableRef), col)).toList();
            return new UniqueConstraintRecord(constraintName, tableRef, colRefs);
        }
    }

    @Override
    public Optional<List<org.eclipse.daanse.sql.jdbc.api.schema.RoleMembership>> getAllRoleMemberships(Connection connection)
            throws SQLException {
        // No ADMIN OPTION and no grantor on SQL Server memberships.
        String sql = """
                SELECT rp.name AS role_name, mp.name AS grantee
                FROM sys.database_role_members drm
                JOIN sys.database_principals rp ON rp.principal_id = drm.role_principal_id
                JOIN sys.database_principals mp ON mp.principal_id = drm.member_principal_id
                ORDER BY grantee, role_name
                """;
        List<org.eclipse.daanse.sql.jdbc.api.schema.RoleMembership> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql);
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                result.add(new org.eclipse.daanse.sql.jdbc.record.schema.RoleMembershipRecord(
                        rs.getString("grantee"), rs.getString("role_name"),
                        Optional.empty(), Optional.empty()));
            }
        }
        return Optional.of(List.copyOf(result));
    }

    @Override
    public Optional<List<org.eclipse.daanse.sql.jdbc.api.schema.DatabasePrincipal>> getAllPrincipals(Connection connection)
            throws SQLException {
        // S/U = users; R/G = roles (groups join like roles). Application roles
        // ('A') are excluded — not grantable to principals.
        String sql = """
                SELECT name, type FROM sys.database_principals
                WHERE type IN ('S', 'U', 'R', 'G')
                ORDER BY name
                """;
        List<org.eclipse.daanse.sql.jdbc.api.schema.DatabasePrincipal> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql);
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String type = rs.getString("type");
                boolean user = "S".equalsIgnoreCase(type) || "U".equalsIgnoreCase(type);
                result.add(new org.eclipse.daanse.sql.jdbc.record.schema.DatabasePrincipalRecord(rs.getString("name"),
                        user ? org.eclipse.daanse.sql.jdbc.api.schema.DatabasePrincipal.KIND_USER : org.eclipse.daanse.sql.jdbc.api.schema.DatabasePrincipal.KIND_ROLE));
            }
        }
        return Optional.of(List.copyOf(result));
    }
}

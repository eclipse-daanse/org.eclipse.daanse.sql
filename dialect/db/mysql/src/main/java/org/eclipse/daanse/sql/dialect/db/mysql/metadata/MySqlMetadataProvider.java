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
package org.eclipse.daanse.sql.dialect.db.mysql.metadata;

import java.sql.Connection;
import java.sql.JDBCType;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
import org.eclipse.daanse.sql.model.schema.ColumnReference;
import org.eclipse.daanse.sql.jdbc.api.schema.DatabasePrincipal;
import org.eclipse.daanse.sql.jdbc.api.schema.Function;
import org.eclipse.daanse.sql.jdbc.api.schema.FunctionColumn;
import org.eclipse.daanse.sql.jdbc.api.schema.FunctionReference;
import org.eclipse.daanse.sql.jdbc.api.schema.ImportedKey;
import org.eclipse.daanse.sql.jdbc.api.schema.ObjectPrivilege;
import org.eclipse.daanse.sql.jdbc.api.schema.Partition;
import org.eclipse.daanse.sql.jdbc.api.schema.PartitionMethod;
import org.eclipse.daanse.sql.model.schema.PrimaryKey;
import org.eclipse.daanse.sql.jdbc.api.schema.Procedure;
import org.eclipse.daanse.sql.jdbc.api.schema.ProcedureColumn;
import org.eclipse.daanse.sql.jdbc.api.schema.ProcedureReference;
import org.eclipse.daanse.sql.jdbc.api.schema.RoleMembership;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.jdbc.api.schema.Sequence;
import org.eclipse.daanse.sql.jdbc.api.schema.TablePrivilege;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.eclipse.daanse.sql.model.schema.Trigger.TriggerEvent;
import org.eclipse.daanse.sql.model.schema.Trigger.TriggerTiming;
import org.eclipse.daanse.sql.model.schema.Trigger;
import org.eclipse.daanse.sql.model.schema.TriggerReference;
import org.eclipse.daanse.sql.jdbc.api.schema.UniqueConstraint;
import org.eclipse.daanse.sql.jdbc.api.schema.ViewDefinition;
import org.eclipse.daanse.sql.jdbc.record.schema.CheckConstraintRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ColumnPrivilegeRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.DatabasePrincipalRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.FunctionColumnRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.FunctionRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ImportedKeyRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.IndexInfoItemRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.IndexInfoRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ObjectPrivilegeRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.PartitionRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.PrimaryKeyRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ProcedureColumnRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ProcedureRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.TablePrivilegeRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.TriggerRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.UniqueConstraintRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ViewDefinitionRecord;
import org.eclipse.daanse.sql.model.schema.ColumnDefinition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The MySql system-catalog/{@code information_schema} reader — the
 * {@link MetadataProvider} overrides extracted 1:1 from the SQL dialect (reading only,
 * no spelling).
 * <p>
 * The schemas of MySQL are its databases, which the JDBC driver reports as catalogs, and
 * {@code information_schema} shows a user the objects it holds a right on, through itself or a role
 * that is active in the session: the structure reads the same in both scopes. A connection reads in
 * {@link MetadataScope#DATABASE} where it holds the rights with which {@code information_schema}
 * shows it the whole database, {@code SELECT}, {@code SHOW VIEW} and {@code TRIGGER} on every
 * object; in this scope the users, roles, memberships and grants are read from the grant tables of
 * the schema {@code mysql}. In
 * {@link MetadataScope#USER}, the user and the roles granted to it, from
 * {@code information_schema.APPLICABLE_ROLES}; the grants to the user from
 * {@code information_schema.TABLE_PRIVILEGES}, {@code COLUMN_PRIVILEGES} and, for the routines,
 * {@code SHOW GRANTS}; those to the active roles from {@code ROLE_TABLE_GRANTS},
 * {@code ROLE_COLUMN_GRANTS} and {@code ROLE_ROUTINE_GRANTS}.
 */
public class MySqlMetadataProvider implements MetadataProvider {


    private static final Logger LOGGER = LoggerFactory.getLogger(MySqlMetadataProvider.class);

    /** The tables of the schema {@code mysql} that {@link MetadataScope#DATABASE} reads. */
    private static final List<String> GRANT_TABLES = List.of("user", "role_edges", "tables_priv", "columns_priv",
            "procs_priv");

    /**
     * The privileges on every object with which {@code information_schema} shows a reader the whole
     * database, as {@code SHOW GRANTS} names them. It shows a reader only the objects it holds a
     * right on, and of these only part: without {@code SELECT} no column, no key, no view's query and
     * no routine; without {@code SHOW VIEW} no view's query; without {@code TRIGGER} no trigger.
     * {@code SELECT} on every object lets a reader read the grant tables too, and every row of every
     * table: MySQL has no right that shows a view's query to a reader that may not select from it.
     */
    private static final List<String> CATALOG_PRIVILEGES = List.of("SELECT", "SHOW VIEW", "TRIGGER");

    private final MetadataScope scope;

    public MySqlMetadataProvider() {
        this(MetadataScope.DATABASE);
    }

    public MySqlMetadataProvider(MetadataScope scope) {
        this.scope = Objects.requireNonNull(scope, "scope");
    }

    @Override
    public MetadataProvider withScope(MetadataScope other) {
        return other == scope ? this : new MySqlMetadataProvider(other);
    }

    @Override
    public MetadataScope scope() {
        return scope;
    }

    @Override
    public MetadataScope effectiveScope(Connection connection) throws SQLException {
        return scope == MetadataScope.DATABASE
                ? MySqlGrants.effectiveScope(connection, CATALOG_PRIVILEGES, GRANT_TABLES)
                : scope;
    }

    /**
     * The databases the server keeps for itself, of those the connection sees: its dictionary
     * {@code mysql}, {@code information_schema}, {@code performance_schema} and {@code sys}. MySQL
     * and MariaDB mark them nowhere; they are the ones their documentation names.
     */
    @Override
    public Set<String> getSystemSchemas(Connection connection) throws SQLException {
        return SystemSchemas.read(connection, """
                SELECT SCHEMA_NAME FROM information_schema.SCHEMATA
                WHERE SCHEMA_NAME IN ('mysql', 'information_schema', 'performance_schema', 'sys')
                """);
    }

    @Override
    public String scopeRequirement() {
        return MySqlGrants.onEveryObject(CATALOG_PRIVILEGES);
    }

    @Override
    public Optional<List<TablePrivilege>> getAllTablePrivileges(Connection connection, String catalog,
            String schemaPattern, String tableNamePattern) throws SQLException {
        String schemaName = resolveSchema(schemaPattern, connection);
        if (scope == MetadataScope.DATABASE) {
            return Optional.of(MySqlGrants.tablesPriv(connection, schemaName, tableNamePattern));
        }
        Set<TablePrivilege> result = new LinkedHashSet<>(
                MySqlGrants.ownTablePrivileges(connection, schemaName, tableNamePattern));
        if (hasRoles(connection)) {
            String sql = """
                    SELECT TABLE_NAME, GRANTOR, GRANTEE, PRIVILEGE_TYPE, IS_GRANTABLE
                    FROM information_schema.ROLE_TABLE_GRANTS
                    WHERE TABLE_SCHEMA = ? AND TABLE_NAME LIKE ?
                    ORDER BY TABLE_NAME, GRANTEE
                    """;
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                ps.setString(1, schemaName);
                ps.setString(2, tableNamePattern == null ? "%" : tableNamePattern);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        TableReference table = new TableReference(
                                Optional.of(new SchemaReference(Optional.empty(), schemaName)),
                                rs.getString("TABLE_NAME"));
                        for (String privilege : MySqlGrants.privileges(rs.getString("PRIVILEGE_TYPE"))) {
                            result.add(new TablePrivilegeRecord(table, MySqlGrants.account(rs.getString("GRANTOR")),
                                    rs.getString("GRANTEE"), privilege, Optional.of(rs.getString("IS_GRANTABLE"))));
                        }
                    }
                }
            }
        }
        return Optional.of(List.copyOf(result));
    }

    @Override
    public Optional<List<ColumnPrivilege>> getColumnPrivileges(Connection connection, String catalog, String schema,
            String tableName, String columnNamePattern) throws SQLException {
        String schemaName = resolveSchema(schema, connection);
        if (scope == MetadataScope.DATABASE) {
            return Optional.of(MySqlGrants.columnsPriv(connection, schemaName, tableName, columnNamePattern));
        }
        Set<ColumnPrivilege> result = new LinkedHashSet<>(
                MySqlGrants.ownColumnPrivileges(connection, schemaName, tableName, columnNamePattern));
        if (hasRoles(connection)) {
            String sql = """
                    SELECT COLUMN_NAME, GRANTOR, GRANTEE, PRIVILEGE_TYPE, IS_GRANTABLE
                    FROM information_schema.ROLE_COLUMN_GRANTS
                    WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND COLUMN_NAME LIKE ?
                    ORDER BY COLUMN_NAME, GRANTEE
                    """;
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                ps.setString(1, schemaName);
                ps.setString(2, tableName);
                ps.setString(3, columnNamePattern == null ? "%" : columnNamePattern);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        ColumnReference column = new ColumnReference(Optional.of(new TableReference(
                                Optional.of(new SchemaReference(Optional.empty(), schemaName)), tableName)),
                                rs.getString("COLUMN_NAME"));
                        for (String privilege : MySqlGrants.privileges(rs.getString("PRIVILEGE_TYPE"))) {
                            result.add(new ColumnPrivilegeRecord(column, MySqlGrants.account(rs.getString("GRANTOR")),
                                    rs.getString("GRANTEE"), privilege, Optional.of(rs.getString("IS_GRANTABLE"))));
                        }
                    }
                }
            }
        }
        return Optional.of(List.copyOf(result));
    }

    @Override
    public Optional<List<ObjectPrivilege>> getAllObjectPrivileges(Connection connection, String catalog,
            String schema) throws SQLException {
        String schemaName = resolveSchema(schema, connection);
        if (scope == MetadataScope.DATABASE) {
            return Optional.of(MySqlGrants.procsPriv(connection, schemaName));
        }
        // The grants on routines to the user only SHOW GRANTS shows.
        Set<ObjectPrivilege> result = new LinkedHashSet<>(MySqlGrants.routinePrivileges(
                MySqlGrants.showGrants(connection, MySqlGrants.currentAccount(connection)), schemaName));
        if (hasRoles(connection)) {
            String sql = """
                    SELECT g.ROUTINE_NAME, COALESCE(r.ROUTINE_TYPE, 'FUNCTION') AS ROUTINE_TYPE, g.GRANTOR,
                            g.GRANTEE, g.PRIVILEGE_TYPE, g.IS_GRANTABLE
                    FROM information_schema.ROLE_ROUTINE_GRANTS g
                    LEFT JOIN information_schema.ROUTINES r ON r.ROUTINE_SCHEMA = g.ROUTINE_SCHEMA
                            AND r.SPECIFIC_NAME = g.SPECIFIC_NAME
                    WHERE g.ROUTINE_SCHEMA = ?
                    ORDER BY g.ROUTINE_NAME, g.GRANTEE
                    """;
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                ps.setString(1, schemaName);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        for (String privilege : MySqlGrants.privileges(rs.getString("PRIVILEGE_TYPE"))) {
                            result.add(new ObjectPrivilegeRecord(rs.getString("ROUTINE_TYPE"), Optional.empty(),
                                    Optional.of(schemaName), rs.getString("ROUTINE_NAME"),
                                    MySqlGrants.account(rs.getString("GRANTOR")), rs.getString("GRANTEE"), privilege,
                                    Optional.of(rs.getString("IS_GRANTABLE"))));
                        }
                    }
                }
            }
        }
        return Optional.of(List.copyOf(result));
    }

    /**
     * Whether the server keeps roles and shows them in {@code information_schema}
     * ({@code APPLICABLE_ROLES} and the {@code ROLE_*_GRANTS} views, MySQL 8.0.19 and later).
     */
    private static boolean hasRoles(Connection connection) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT 1 FROM information_schema.TABLES
                WHERE TABLE_SCHEMA = 'information_schema' AND TABLE_NAME = 'APPLICABLE_ROLES'
                """); ResultSet rs = ps.executeQuery()) {
            return rs.next();
        }
    }


    /** The types whose literal default is written as a number or a bit value, unquoted. */
    private static final Set<String> UNQUOTED_DEFAULT_TYPES = Set.of("tinyint", "smallint", "mediumint", "int",
            "integer", "bigint", "decimal", "numeric", "float", "double", "real", "bit", "year", "bool", "boolean");

    /**
     * The columns of a schema as the JDBC driver reports them, a schema being a catalog, each with its
     * default as MySQL writes it in SQL. MySQL keeps a literal default unquoted in
     * {@code information_schema.COLUMNS}, and Connector/J reports it so: {@code NEW} for
     * {@code DEFAULT 'NEW'}, where JDBC asks for a quoted literal, and a reader cannot tell it from an
     * expression. The provider reads the defaults of the schema in one query and gives them as
     * {@link #columnDefault} writes them.
     */
    @Override
    public Optional<List<ColumnDefinition>> getAllColumnDefinitions(Connection connection, String catalog,
            String schemaPattern, String tableNamePattern, String columnNamePattern) throws SQLException {
        String schemaName = resolveSchema(schemaPattern, connection);
        String sql = """
                SELECT TABLE_NAME, COLUMN_NAME, COLUMN_DEFAULT, DATA_TYPE, EXTRA
                FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = ?
                """;
        Map<List<String>, String> defaults = new HashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    defaults.put(List.of(rs.getString("TABLE_NAME"), rs.getString("COLUMN_NAME")),
                            columnDefault(rs.getString("COLUMN_DEFAULT"), rs.getString("DATA_TYPE"),
                                    rs.getString("EXTRA")));
                }
            }
        }
        return Optional.of(DriverMetadata.columns(connection, this, schemaName, null, tableNamePattern,
                columnNamePattern, (schema, table, column) -> null, (namespace, table, column, driverDefault) -> {
                    List<String> key = List.of(table, column);
                    return defaults.containsKey(key) ? defaults.get(key) : driverDefault;
                }));
    }

    /**
     * A column's default as MySQL writes it in SQL, from {@code information_schema.COLUMNS}: an
     * expression, which {@code EXTRA} marks {@code DEFAULT_GENERATED} ({@code CURRENT_TIMESTAMP},
     * {@code (1 + 1)}), as MySQL gives it, with the quotes and backslashes it escapes in the text
     * unescaped; a literal of a number or bit type as it is ({@code 5}, {@code b'1'}), and a hexadecimal
     * literal ({@code 0x6162}); any other literal, of a text, date, time or enumeration, quoted, a quote
     * doubled and a backslash escaped ({@code 'it''s'}). {@code null} for none.
     */
    static String columnDefault(String columnDefault, String dataType, String extra) {
        if (columnDefault == null) {
            return null;
        }
        if (extra != null && extra.toUpperCase(Locale.ROOT).contains("DEFAULT_GENERATED")) {
            StringBuilder unescaped = new StringBuilder(columnDefault.length());
            for (int i = 0; i < columnDefault.length(); i++) {
                char c = columnDefault.charAt(i);
                if (c == '\\' && i + 1 < columnDefault.length()) {
                    c = columnDefault.charAt(++i);
                }
                unescaped.append(c);
            }
            return unescaped.toString();
        }
        String type = dataType == null ? "" : dataType.toLowerCase(Locale.ROOT);
        if (UNQUOTED_DEFAULT_TYPES.contains(type) || columnDefault.startsWith("0x")) {
            return columnDefault;
        }
        return "'" + columnDefault.replace("\\", "\\\\").replace("'", "''") + "'";
    }


    @Override
    public List<Trigger> getAllTriggers(Connection connection, String catalog, String schema) throws SQLException {
        String sql = """
                SELECT TRIGGER_NAME, EVENT_OBJECT_TABLE, ACTION_TIMING, EVENT_MANIPULATION,
                        ACTION_STATEMENT, ACTION_ORIENTATION
                FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA = ?
                ORDER BY EVENT_OBJECT_TABLE, TRIGGER_NAME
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
                SELECT TRIGGER_NAME, EVENT_OBJECT_TABLE, ACTION_TIMING, EVENT_MANIPULATION,
                        ACTION_STATEMENT, ACTION_ORIENTATION
                FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA = ? AND EVENT_OBJECT_TABLE = ?
                ORDER BY TRIGGER_NAME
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
        // MySQL does NOT support sequences
        return List.of();
    }


    @Override
    public List<Partition> getAllPartitions(Connection connection, String catalog, String schema) throws SQLException {
        // INFORMATION_SCHEMA.PARTITIONS returns one row per non-partitioned table with
        // PARTITION_NAME=NULL, plus one row per (partition, sub-partition) for
        // partitioned tables.
        // We filter out the PARTITION_NAME IS NULL rows.
        String sql = """
                SELECT TABLE_NAME, PARTITION_NAME, SUBPARTITION_NAME,
                        PARTITION_METHOD, SUBPARTITION_METHOD,
                        PARTITION_EXPRESSION, SUBPARTITION_EXPRESSION,
                        PARTITION_DESCRIPTION,
                        PARTITION_ORDINAL_POSITION, SUBPARTITION_ORDINAL_POSITION,
                        TABLE_ROWS
                FROM information_schema.PARTITIONS
                WHERE TABLE_SCHEMA = ? AND PARTITION_NAME IS NOT NULL
                ORDER BY TABLE_NAME, PARTITION_ORDINAL_POSITION, SUBPARTITION_ORDINAL_POSITION
                """;
        String schemaName = resolveSchema(schema, connection);
        List<Partition> partitions = new ArrayList<>();
        Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String tableName = rs.getString("TABLE_NAME");
                    String partitionName = rs.getString("PARTITION_NAME");
                    String subPartitionName = rs.getString("SUBPARTITION_NAME");
                    boolean isSub = subPartitionName != null;

                    String name = isSub ? subPartitionName : partitionName;
                    String methodStr = rs.getString(isSub ? "SUBPARTITION_METHOD" : "PARTITION_METHOD");
                    PartitionMethod method = mapPartitionMethod(methodStr);
                    String expression = rs.getString(isSub ? "SUBPARTITION_EXPRESSION" : "PARTITION_EXPRESSION");
                    String description = rs.getString("PARTITION_DESCRIPTION");
                    int ordinal = rs.getInt(isSub ? "SUBPARTITION_ORDINAL_POSITION" : "PARTITION_ORDINAL_POSITION");
                    Optional<Integer> oOrdinal = rs.wasNull() ? Optional.empty() : Optional.of(ordinal);
                    long rowCount = rs.getLong("TABLE_ROWS");
                    Optional<Long> oRowCount = rs.wasNull() ? Optional.empty() : Optional.of(rowCount);

                    TableReference tableRef = new TableReference(oSchema, tableName);
                    partitions.add(new PartitionRecord(name, tableRef, oOrdinal, method,
                            expression == null ? Optional.empty() : Optional.of(expression),
                            description == null ? Optional.empty() : Optional.of(description), oRowCount,
                            isSub ? Optional.of(partitionName) : Optional.empty(), Optional.empty(), Optional.empty()));
                }
            }
        } catch (SQLException e) {
            PassedOver.warn(LOGGER, "partitions", schemaName, "the partitions of its tables", e);
            return List.of();
        }
        return List.copyOf(partitions);
    }


    private static PartitionMethod mapPartitionMethod(String raw) {
        if (raw == null) {
            return PartitionMethod.OTHER;
        }
        return switch (raw.toUpperCase(java.util.Locale.ROOT)) {
        case "RANGE", "RANGE COLUMNS" -> PartitionMethod.RANGE;
        case "LIST", "LIST COLUMNS" -> PartitionMethod.LIST;
        case "HASH" -> PartitionMethod.HASH;
        case "KEY" -> PartitionMethod.KEY;
        case "LINEAR HASH" -> PartitionMethod.LINEAR_HASH;
        case "LINEAR KEY" -> PartitionMethod.LINEAR_KEY;
        default -> PartitionMethod.OTHER;
        };
    }


    @Override
    public List<CheckConstraint> getAllCheckConstraints(Connection connection, String catalog, String schema)
            throws SQLException {
        String sql = """
                SELECT cc.CONSTRAINT_NAME, cc.CHECK_CLAUSE, tc.TABLE_NAME
                FROM information_schema.CHECK_CONSTRAINTS cc
                JOIN information_schema.TABLE_CONSTRAINTS tc
                    ON cc.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA AND cc.CONSTRAINT_NAME = tc.CONSTRAINT_NAME
                WHERE cc.CONSTRAINT_SCHEMA = ? AND tc.CONSTRAINT_TYPE = 'CHECK'
                ORDER BY tc.TABLE_NAME, cc.CONSTRAINT_NAME
                """;
        String schemaName = resolveSchema(schema, connection);
        List<CheckConstraint> constraints = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String constraintName = rs.getString("CONSTRAINT_NAME");
                    String checkClause = rs.getString("CHECK_CLAUSE");
                    String tableName = rs.getString("TABLE_NAME");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                    TableReference tableRef = new TableReference(oSchema, tableName);

                    constraints.add(new CheckConstraintRecord(constraintName, tableRef, checkClause));
                }
            }
        } catch (SQLException e) {
            checkConstraintsNotRead(schemaName, e);
        }
        return List.copyOf(constraints);
    }

    /**
     * CHECK_CONSTRAINTS is only available in MySQL 8.0.16+; an older server parses a check and
     * keeps nothing of it, so the snapshot lacks nothing there.
     */
    private static void checkConstraintsNotRead(String schemaName, SQLException e) {
        if (PassedOver.noSuchTable(e)) {
            LOGGER.debug("Could not query CHECK_CONSTRAINTS (requires MySQL 8.0.16+)", e);
        } else {
            PassedOver.warn(LOGGER, "check constraints", schemaName, "its check constraints", e);
        }
    }


    @Override
    public List<CheckConstraint> getCheckConstraints(Connection connection, String catalog, String schema,
            String tableName) throws SQLException {
        String sql = """
                SELECT cc.CONSTRAINT_NAME, cc.CHECK_CLAUSE, tc.TABLE_NAME
                FROM information_schema.CHECK_CONSTRAINTS cc
                JOIN information_schema.TABLE_CONSTRAINTS tc
                    ON cc.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA AND cc.CONSTRAINT_NAME = tc.CONSTRAINT_NAME
                WHERE cc.CONSTRAINT_SCHEMA = ? AND tc.TABLE_NAME = ? AND tc.CONSTRAINT_TYPE = 'CHECK'
                ORDER BY cc.CONSTRAINT_NAME
                """;
        String schemaName = resolveSchema(schema, connection);
        List<CheckConstraint> constraints = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            ps.setString(2, tableName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String constraintName = rs.getString("CONSTRAINT_NAME");
                    String checkClause = rs.getString("CHECK_CLAUSE");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                    TableReference tableRef = new TableReference(oSchema, tableName);

                    constraints.add(new CheckConstraintRecord(constraintName, tableRef, checkClause));
                }
            }
        } catch (SQLException e) {
            checkConstraintsNotRead(schemaName, e);
        }
        return List.copyOf(constraints);
    }


    @Override
    public List<UniqueConstraint> getAllUniqueConstraints(Connection connection, String catalog, String schema)
            throws SQLException {
        String sql = """
                SELECT tc.CONSTRAINT_NAME, tc.TABLE_NAME, kcu.COLUMN_NAME, kcu.ORDINAL_POSITION
                FROM information_schema.TABLE_CONSTRAINTS tc
                JOIN information_schema.KEY_COLUMN_USAGE kcu
                    ON tc.CONSTRAINT_SCHEMA = kcu.CONSTRAINT_SCHEMA AND tc.CONSTRAINT_NAME = kcu.CONSTRAINT_NAME AND tc.TABLE_NAME = kcu.TABLE_NAME
                WHERE tc.CONSTRAINT_TYPE = 'UNIQUE' AND tc.TABLE_SCHEMA = ?
                ORDER BY tc.TABLE_NAME, tc.CONSTRAINT_NAME, kcu.ORDINAL_POSITION
                """;
        return readUniqueConstraints(connection, sql, schema, null);
    }


    @Override
    public List<UniqueConstraint> getUniqueConstraints(Connection connection, String catalog, String schema,
            String tableName) throws SQLException {
        String sql = """
                SELECT tc.CONSTRAINT_NAME, tc.TABLE_NAME, kcu.COLUMN_NAME, kcu.ORDINAL_POSITION
                FROM information_schema.TABLE_CONSTRAINTS tc
                JOIN information_schema.KEY_COLUMN_USAGE kcu
                    ON tc.CONSTRAINT_SCHEMA = kcu.CONSTRAINT_SCHEMA AND tc.CONSTRAINT_NAME = kcu.CONSTRAINT_NAME AND tc.TABLE_NAME = kcu.TABLE_NAME
                WHERE tc.CONSTRAINT_TYPE = 'UNIQUE' AND tc.TABLE_SCHEMA = ? AND tc.TABLE_NAME = ?
                ORDER BY tc.CONSTRAINT_NAME, kcu.ORDINAL_POSITION
                """;
        return readUniqueConstraints(connection, sql, schema, tableName);
    }


    @Override
    public Optional<List<PrimaryKey>> getAllPrimaryKeys(Connection connection, String catalog, String schema)
            throws SQLException {
        String sql = """
                SELECT tc.TABLE_NAME, tc.CONSTRAINT_NAME, kcu.COLUMN_NAME, kcu.ORDINAL_POSITION
                FROM information_schema.TABLE_CONSTRAINTS tc
                JOIN information_schema.KEY_COLUMN_USAGE kcu
                    ON tc.CONSTRAINT_SCHEMA = kcu.CONSTRAINT_SCHEMA AND tc.CONSTRAINT_NAME = kcu.CONSTRAINT_NAME AND tc.TABLE_NAME = kcu.TABLE_NAME
                WHERE tc.CONSTRAINT_TYPE = 'PRIMARY KEY' AND tc.TABLE_SCHEMA = ?
                ORDER BY tc.TABLE_NAME, kcu.ORDINAL_POSITION
                """;
        String schemaName = resolveSchema(schema, connection);
        Map<String, PkBuilder> pkMap = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String constraintName = rs.getString("CONSTRAINT_NAME");
                    String tableName = rs.getString("TABLE_NAME");
                    String columnName = rs.getString("COLUMN_NAME");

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
                SELECT tc.CONSTRAINT_NAME AS FK_NAME, kcu.TABLE_NAME AS FK_TABLE, kcu.COLUMN_NAME AS FK_COLUMN,
                        kcu.REFERENCED_TABLE_NAME AS PK_TABLE, kcu.REFERENCED_TABLE_SCHEMA AS PK_SCHEMA,
                        kcu.TABLE_SCHEMA AS FK_SCHEMA, kcu.REFERENCED_COLUMN_NAME AS PK_COLUMN,
                        kcu.ORDINAL_POSITION AS KEY_SEQ, rc.DELETE_RULE, rc.UPDATE_RULE
                FROM information_schema.TABLE_CONSTRAINTS tc
                JOIN information_schema.KEY_COLUMN_USAGE kcu
                    ON tc.CONSTRAINT_SCHEMA = kcu.CONSTRAINT_SCHEMA AND tc.CONSTRAINT_NAME = kcu.CONSTRAINT_NAME AND tc.TABLE_NAME = kcu.TABLE_NAME
                JOIN information_schema.REFERENTIAL_CONSTRAINTS rc
                    ON tc.CONSTRAINT_SCHEMA = rc.CONSTRAINT_SCHEMA AND tc.CONSTRAINT_NAME = rc.CONSTRAINT_NAME
                WHERE tc.CONSTRAINT_TYPE = 'FOREIGN KEY' AND tc.TABLE_SCHEMA = ?
                ORDER BY kcu.TABLE_NAME, tc.CONSTRAINT_NAME, kcu.ORDINAL_POSITION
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
        // Symmetric to getAllImportedKeys: find FKs that reference tables in this
        // schema.
        String sql = """
                SELECT tc.CONSTRAINT_NAME AS FK_NAME, kcu.TABLE_NAME AS FK_TABLE, kcu.COLUMN_NAME AS FK_COLUMN,
                        kcu.REFERENCED_TABLE_NAME AS PK_TABLE, kcu.REFERENCED_TABLE_SCHEMA AS PK_SCHEMA,
                        kcu.TABLE_SCHEMA AS FK_SCHEMA, kcu.REFERENCED_COLUMN_NAME AS PK_COLUMN,
                        kcu.ORDINAL_POSITION AS KEY_SEQ, rc.DELETE_RULE, rc.UPDATE_RULE
                FROM information_schema.TABLE_CONSTRAINTS tc
                JOIN information_schema.KEY_COLUMN_USAGE kcu
                    ON tc.CONSTRAINT_SCHEMA = kcu.CONSTRAINT_SCHEMA AND tc.CONSTRAINT_NAME = kcu.CONSTRAINT_NAME AND tc.TABLE_NAME = kcu.TABLE_NAME
                JOIN information_schema.REFERENTIAL_CONSTRAINTS rc
                    ON tc.CONSTRAINT_SCHEMA = rc.CONSTRAINT_SCHEMA AND tc.CONSTRAINT_NAME = rc.CONSTRAINT_NAME
                WHERE tc.CONSTRAINT_TYPE = 'FOREIGN KEY' AND kcu.REFERENCED_TABLE_SCHEMA = ?
                ORDER BY kcu.REFERENCED_TABLE_NAME, tc.CONSTRAINT_NAME, kcu.ORDINAL_POSITION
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


    /**
     * The indexes of a schema. MySQL makes an index for a foreign key whose columns have no usable
     * index and says so nowhere: a non-unique index with the name of a foreign key of its table,
     * over exactly that key's columns in order, is marked as made for a constraint.
     */
    @Override
    public Optional<List<IndexInfo>> getAllIndexInfo(Connection connection, String catalog, String schema)
            throws SQLException {
        String sql = """
                SELECT TABLE_NAME, INDEX_NAME, COLUMN_NAME, SEQ_IN_INDEX, NON_UNIQUE, INDEX_TYPE, CARDINALITY,
                        COLLATION
                FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = ?
                ORDER BY TABLE_NAME, INDEX_NAME, SEQ_IN_INDEX
                """;
        String schemaName = resolveSchema(schema, connection);
        Map<List<String>, List<String>> foreignKeys = foreignKeyColumns(connection, schemaName);
        // the rows of each index of each table, in order
        Map<String, Map<String, List<IndexRow>>> tableIndexMap = new LinkedHashMap<>();
        Map<String, TableReference> tableRefs = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String tableName = rs.getString("TABLE_NAME");
                    String indexName = rs.getString("INDEX_NAME");
                    IndexRow row = new IndexRow(rs.getString("COLUMN_NAME"), rs.getInt("SEQ_IN_INDEX"),
                            rs.getBoolean("NON_UNIQUE"), rs.getString("INDEX_TYPE"), rs.getLong("CARDINALITY"),
                            rs.getString("COLLATION"));
                    tableRefs.computeIfAbsent(tableName, k -> new TableReference(
                            Optional.of(new SchemaReference(Optional.empty(), schemaName)), k));
                    tableIndexMap.computeIfAbsent(tableName, k -> new LinkedHashMap<>())
                            .computeIfAbsent(indexName, k -> new ArrayList<>()).add(row);
                }
            }
        }
        List<IndexInfo> result = new ArrayList<>();
        for (Map.Entry<String, Map<String, List<IndexRow>>> tableEntry : tableIndexMap.entrySet()) {
            TableReference tableRef = tableRefs.get(tableEntry.getKey());
            List<IndexInfoItem> allItems = new ArrayList<>();
            for (Map.Entry<String, List<IndexRow>> indexEntry : tableEntry.getValue().entrySet()) {
                String indexName = indexEntry.getKey();
                List<IndexRow> rows = indexEntry.getValue();
                List<String> keyColumns = foreignKeys.get(List.of(tableEntry.getKey(), indexName));
                boolean madeForForeignKey = keyColumns != null && rows.stream().allMatch(IndexRow::nonUnique)
                        && keyColumns.equals(rows.stream().map(IndexRow::column).toList());
                for (IndexRow row : rows) {
                    Optional<ColumnReference> colRef = Optional.ofNullable(row.column())
                            .map(cn -> new ColumnReference(Optional.of(tableRef), cn));
                    // STATISTICS has no pages and no filter condition
                    allItems.add(new IndexInfoItemRecord(Optional.ofNullable(indexName),
                            mapMySqlIndexType(row.indexType()), colRef, row.seqInIndex(), row.ascending(),
                            row.cardinality(), 0L, Optional.empty(), !row.nonUnique(), madeForForeignKey));
                }
            }
            result.add(new IndexInfoRecord(tableRef, List.copyOf(allItems)));
        }
        return Optional.of(List.copyOf(result));
    }

    /**
     * One row of {@code information_schema.STATISTICS}: a column of an index. Its collation is
     * {@code A} for ascending, {@code D} for descending (MySQL 8, MariaDB 10.8) and none where the
     * index keeps no order.
     */
    private record IndexRow(String column, int seqInIndex, boolean nonUnique, String indexType, long cardinality,
            String collation) {

        Optional<Boolean> ascending() {
            return Optional.ofNullable(collation).map(c -> !"D".equalsIgnoreCase(c));
        }
    }

    /** The columns of each foreign key of a schema, in order, by the key's table and name. */
    private static Map<List<String>, List<String>> foreignKeyColumns(Connection connection, String schemaName)
            throws SQLException {
        String sql = """
                SELECT TABLE_NAME, CONSTRAINT_NAME, COLUMN_NAME
                FROM information_schema.KEY_COLUMN_USAGE
                WHERE TABLE_SCHEMA = ? AND REFERENCED_TABLE_NAME IS NOT NULL
                ORDER BY TABLE_NAME, CONSTRAINT_NAME, ORDINAL_POSITION
                """;
        Map<List<String>, List<String>> result = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.computeIfAbsent(List.of(rs.getString("TABLE_NAME"), rs.getString("CONSTRAINT_NAME")),
                            k -> new ArrayList<>()).add(rs.getString("COLUMN_NAME"));
                }
            }
        }
        return result;
    }


    @Override
    public List<ViewDefinition> getAllViewDefinitions(Connection connection, String catalog, String schema)
            throws SQLException {
        String sql = """
                SELECT TABLE_NAME, VIEW_DEFINITION FROM information_schema.VIEWS WHERE TABLE_SCHEMA = ?
                ORDER BY TABLE_NAME
                """;
        String schemaName = resolveSchema(schema, connection);
        List<ViewDefinition> views = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String tableName = rs.getString("TABLE_NAME");
                    String viewDef = rs.getString("VIEW_DEFINITION");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                    TableReference viewRef = new TableReference(oSchema, tableName, "VIEW");

                    views.add(new ViewDefinitionRecord(viewRef, Optional.ofNullable(viewDef), Optional.empty()));
                }
            }
        }
        return List.copyOf(views);
    }


    @Override
    public List<Procedure> getAllProcedures(Connection connection, String catalog, String schema) throws SQLException {
        String schemaName = resolveSchema(schema, connection);
        Map<String, List<ProcedureColumn>> paramMap = loadProcedureColumns(connection, schemaName);

        String sql = """
                SELECT ROUTINE_NAME, SPECIFIC_NAME, ROUTINE_COMMENT, ROUTINE_DEFINITION, ROUTINE_BODY
                FROM information_schema.ROUTINES
                WHERE ROUTINE_SCHEMA = ? AND ROUTINE_TYPE = 'PROCEDURE'
                ORDER BY ROUTINE_NAME
                """;
        List<Procedure> procedures = new ArrayList<>();
        PassedOver.PerObject unread = PassedOver.objects(LOGGER, "procedure definitions", "procedures",
                "their CREATE statements");
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String routineName = rs.getString("ROUTINE_NAME");
                    String specificName = rs.getString("SPECIFIC_NAME");
                    String remarks = rs.getString("ROUTINE_COMMENT");
                    String body = rs.getString("ROUTINE_DEFINITION");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                    List<ProcedureColumn> cols = paramMap.getOrDefault(specificName, List.of());

                    Optional<String> fullDef = showCreateRoutine(connection, "PROCEDURE", schemaName, routineName,
                            unread);

                    procedures.add(new ProcedureRecord(new ProcedureReference(oSchema, routineName, specificName),
                            Procedure.ProcedureType.NO_RESULT, Optional.ofNullable(remarks), cols,
                            Optional.ofNullable(body), fullDef, Optional.empty(),
                            Optional.ofNullable(rs.getString("ROUTINE_BODY")).map(l -> l.toLowerCase(Locale.ROOT))));
                }
            }
        }
        unread.report(schemaName);
        return List.copyOf(procedures);
    }


    @Override
    public List<Function> getAllFunctions(Connection connection, String catalog, String schema) throws SQLException {
        String schemaName = resolveSchema(schema, connection);
        Map<String, List<FunctionColumn>> paramMap = loadFunctionColumns(connection, schemaName);

        String sql = """
                SELECT ROUTINE_NAME, SPECIFIC_NAME, ROUTINE_COMMENT, ROUTINE_DEFINITION, ROUTINE_BODY
                FROM information_schema.ROUTINES
                WHERE ROUTINE_SCHEMA = ? AND ROUTINE_TYPE = 'FUNCTION'
                ORDER BY ROUTINE_NAME
                """;
        List<Function> functions = new ArrayList<>();
        PassedOver.PerObject unread = PassedOver.objects(LOGGER, "function definitions", "functions",
                "their CREATE statements");
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String routineName = rs.getString("ROUTINE_NAME");
                    String specificName = rs.getString("SPECIFIC_NAME");
                    String remarks = rs.getString("ROUTINE_COMMENT");
                    String body = rs.getString("ROUTINE_DEFINITION");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                    List<FunctionColumn> cols = paramMap.getOrDefault(specificName, List.of());

                    Optional<String> fullDef = showCreateRoutine(connection, "FUNCTION", schemaName, routineName,
                            unread);

                    functions.add(new FunctionRecord(new FunctionReference(oSchema, routineName, specificName),
                            Function.FunctionType.NO_TABLE, Optional.ofNullable(remarks), cols,
                            Optional.ofNullable(body), fullDef, Optional.empty(),
                            Optional.ofNullable(rs.getString("ROUTINE_BODY")).map(l -> l.toLowerCase(Locale.ROOT))));
                }
            }
        }
        unread.report(schemaName);
        return List.copyOf(functions);
    }


    private Optional<String> showCreateRoutine(Connection connection, String kind, String schemaName, String name,
            PassedOver.PerObject unread) {
        String quotedSchema = "`" + schemaName.replace("`", "``") + "`";
        String quotedName = "`" + name.replace("`", "``") + "`";
        String sql = "SHOW CREATE " + kind + " " + quotedSchema + "." + quotedName;
        try (PreparedStatement ps = connection.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                String col = "Create " + kind.charAt(0) + kind.substring(1).toLowerCase();
                String def = rs.getString(col);
                return Optional.ofNullable(def);
            }
        } catch (SQLException e) {
            unread.failed(name, e);
        }
        return Optional.empty();
    }


    private Map<String, List<ProcedureColumn>> loadProcedureColumns(Connection connection, String schemaName)
            throws SQLException {
        String sql = """
                SELECT SPECIFIC_NAME, PARAMETER_NAME, PARAMETER_MODE, DATA_TYPE,
                        ORDINAL_POSITION, NUMERIC_PRECISION, NUMERIC_SCALE
                FROM information_schema.PARAMETERS
                WHERE SPECIFIC_SCHEMA = ? AND ORDINAL_POSITION > 0
                ORDER BY SPECIFIC_NAME, ORDINAL_POSITION
                """;
        Map<String, List<ProcedureColumn>> result = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String specificName = rs.getString("SPECIFIC_NAME");
                    String paramName = rs.getString("PARAMETER_NAME");
                    String paramMode = rs.getString("PARAMETER_MODE");
                    String dataType = rs.getString("DATA_TYPE");
                    int ordinalPosition = rs.getInt("ORDINAL_POSITION");
                    int precision = rs.getInt("NUMERIC_PRECISION");
                    boolean precisionNull = rs.wasNull();
                    int scale = rs.getInt("NUMERIC_SCALE");
                    boolean scaleNull = rs.wasNull();

                    ProcedureColumn.ColumnType colType = mapProcedureColumnType(paramMode);
                    JDBCType jdbcType = mapMySqlJdbcType(dataType);

                    ProcedureColumn col = new ProcedureColumnRecord(paramName != null ? paramName : "", colType,
                            jdbcType, dataType != null ? dataType : "",
                            precisionNull ? OptionalInt.empty() : OptionalInt.of(precision),
                            scaleNull ? OptionalInt.empty() : OptionalInt.of(scale), OptionalInt.of(10),
                            ProcedureColumn.Nullability.UNKNOWN, Optional.empty(), Optional.empty(), ordinalPosition);

                    result.computeIfAbsent(specificName, k -> new ArrayList<>()).add(col);
                }
            }
        }
        return result;
    }


    private Map<String, List<FunctionColumn>> loadFunctionColumns(Connection connection, String schemaName)
            throws SQLException {
        String sql = """
                SELECT SPECIFIC_NAME, PARAMETER_NAME, PARAMETER_MODE, DATA_TYPE,
                        ORDINAL_POSITION, NUMERIC_PRECISION, NUMERIC_SCALE
                FROM information_schema.PARAMETERS
                WHERE SPECIFIC_SCHEMA = ?
                ORDER BY SPECIFIC_NAME, ORDINAL_POSITION
                """;
        Map<String, List<FunctionColumn>> result = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String specificName = rs.getString("SPECIFIC_NAME");
                    String paramName = rs.getString("PARAMETER_NAME");
                    String paramMode = rs.getString("PARAMETER_MODE");
                    String dataType = rs.getString("DATA_TYPE");
                    int ordinalPosition = rs.getInt("ORDINAL_POSITION");
                    int precision = rs.getInt("NUMERIC_PRECISION");
                    boolean precisionNull = rs.wasNull();
                    int scale = rs.getInt("NUMERIC_SCALE");
                    boolean scaleNull = rs.wasNull();

                    FunctionColumn.ColumnType colType = mapFunctionColumnType(paramMode);
                    JDBCType jdbcType = mapMySqlJdbcType(dataType);

                    FunctionColumn col = new FunctionColumnRecord(paramName != null ? paramName : "", colType, jdbcType,
                            dataType != null ? dataType : "",
                            precisionNull ? OptionalInt.empty() : OptionalInt.of(precision),
                            scaleNull ? OptionalInt.empty() : OptionalInt.of(scale), OptionalInt.of(10),
                            FunctionColumn.Nullability.UNKNOWN, Optional.empty(), OptionalInt.empty(), ordinalPosition);

                    result.computeIfAbsent(specificName, k -> new ArrayList<>()).add(col);
                }
            }
        }
        return result;
    }


    private static ProcedureColumn.ColumnType mapProcedureColumnType(String mode) {
        if (mode == null) {
            return ProcedureColumn.ColumnType.UNKNOWN;
        }
        return switch (mode.toUpperCase()) {
        case "IN" -> ProcedureColumn.ColumnType.IN;
        case "OUT" -> ProcedureColumn.ColumnType.OUT;
        case "INOUT" -> ProcedureColumn.ColumnType.INOUT;
        default -> ProcedureColumn.ColumnType.UNKNOWN;
        };
    }


    private static FunctionColumn.ColumnType mapFunctionColumnType(String mode) {
        if (mode == null) {
            return FunctionColumn.ColumnType.UNKNOWN;
        }
        return switch (mode.toUpperCase()) {
        case "IN" -> FunctionColumn.ColumnType.IN;
        case "OUT" -> FunctionColumn.ColumnType.OUT;
        case "INOUT" -> FunctionColumn.ColumnType.INOUT;
        default -> FunctionColumn.ColumnType.UNKNOWN;
        };
    }


    private static JDBCType mapMySqlJdbcType(String dataType) {
        if (dataType == null) {
            return JDBCType.OTHER;
        }
        try {
            return JDBCType.valueOf(dataType.toUpperCase().replace(" ", "_"));
        } catch (IllegalArgumentException e) {
            return switch (dataType.toUpperCase()) {
            case "INT" -> JDBCType.INTEGER;
            case "MEDIUMINT" -> JDBCType.INTEGER;
            case "TINYINT" -> JDBCType.TINYINT;
            case "BOOL", "BOOLEAN" -> JDBCType.BOOLEAN;
            case "TEXT", "MEDIUMTEXT", "LONGTEXT", "TINYTEXT" -> JDBCType.VARCHAR;
            case "DATETIME" -> JDBCType.TIMESTAMP;
            case "ENUM", "SET", "JSON", "GEOMETRY" -> JDBCType.OTHER;
            default -> JDBCType.OTHER;
            };
        }
    }


    private Trigger readTrigger(ResultSet rs, String schemaName) throws SQLException {
        String triggerName = rs.getString("TRIGGER_NAME");
        String tableName = rs.getString("EVENT_OBJECT_TABLE");
        String actionTiming = rs.getString("ACTION_TIMING");
        String eventManipulation = rs.getString("EVENT_MANIPULATION");
        String actionStatement = rs.getString("ACTION_STATEMENT");
        String actionOrientation = rs.getString("ACTION_ORIENTATION");

        Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
        TableReference tableRef = new TableReference(oSchema, tableName);

        TriggerTiming timing = mapTriggerTiming(actionTiming);
        TriggerEvent event = mapTriggerEvent(eventManipulation);

        return new TriggerRecord(new TriggerReference(tableRef, triggerName), timing, event,
                Optional.ofNullable(actionStatement), Optional.empty(), Optional.ofNullable(actionOrientation));
    }


    /** A foreign key row; each side in its own schema (database), so a key across them points at the right table. */
    private ImportedKey readImportedKey(ResultSet rs) throws SQLException {
        String fkName = rs.getString("FK_NAME");
        String fkTable = rs.getString("FK_TABLE");
        String fkColumn = rs.getString("FK_COLUMN");
        String pkTable = rs.getString("PK_TABLE");
        String pkColumn = rs.getString("PK_COLUMN");
        int keySeq = rs.getInt("KEY_SEQ");
        String deleteRule = rs.getString("DELETE_RULE");
        String updateRule = rs.getString("UPDATE_RULE");

        // FK side
        Optional<SchemaReference> fkSchemaRef = Optional.of(new SchemaReference(Optional.empty(),
                rs.getString("FK_SCHEMA")));
        TableReference fkTableRef = new TableReference(fkSchemaRef, fkTable);
        ColumnReference fkColRef = new ColumnReference(Optional.of(fkTableRef), fkColumn);

        // PK side
        Optional<SchemaReference> pkSchemaRef = Optional.of(new SchemaReference(Optional.empty(),
                rs.getString("PK_SCHEMA")));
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
                    String constraintName = rs.getString("CONSTRAINT_NAME");
                    String table = rs.getString("TABLE_NAME");
                    String columnName = rs.getString("COLUMN_NAME");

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
        // MySQL uses catalog as database name
        String catalog = connection.getCatalog();
        if (catalog != null) {
            return catalog;
        }
        return connection.getSchema() != null ? connection.getSchema() : "";
    }


    private static TriggerTiming mapTriggerTiming(String timing) {
        if (timing == null) {
            return TriggerTiming.AFTER;
        }
        return switch (timing.toUpperCase()) {
        case "BEFORE" -> TriggerTiming.BEFORE;
        default -> TriggerTiming.AFTER;
        };
    }


    private static TriggerEvent mapTriggerEvent(String event) {
        if (event == null) {
            return TriggerEvent.INSERT;
        }
        return switch (event.toUpperCase()) {
        case "UPDATE" -> TriggerEvent.UPDATE;
        case "DELETE" -> TriggerEvent.DELETE;
        default -> TriggerEvent.INSERT;
        };
    }


    private static ImportedKey.ReferentialAction mapReferentialAction(String action) {
        if (action == null) {
            return ImportedKey.ReferentialAction.NO_ACTION;
        }
        return switch (action.toUpperCase()) {
        case "CASCADE" -> ImportedKey.ReferentialAction.CASCADE;
        case "SET NULL" -> ImportedKey.ReferentialAction.SET_NULL;
        case "SET DEFAULT" -> ImportedKey.ReferentialAction.SET_DEFAULT;
        case "RESTRICT" -> ImportedKey.ReferentialAction.RESTRICT;
        default -> ImportedKey.ReferentialAction.NO_ACTION;
        };
    }


    private static IndexInfoItem.IndexType mapMySqlIndexType(String indexType) {
        if (indexType == null) {
            return IndexInfoItem.IndexType.TABLE_INDEX_OTHER;
        }
        return switch (indexType.toUpperCase()) {
        case "HASH" -> IndexInfoItem.IndexType.TABLE_INDEX_HASHED;
        case "BTREE", "FULLTEXT", "SPATIAL" -> IndexInfoItem.IndexType.TABLE_INDEX_OTHER;
        default -> IndexInfoItem.IndexType.TABLE_INDEX_OTHER;
        };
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
        if (scope == MetadataScope.USER) {
            return Optional.of(applicableRoles(connection));
        }
        // mysql.role_edges (8.0+); needs privileges on the mysql schema.
        String sql = """
                SELECT FROM_USER AS role_name, TO_USER AS grantee, WITH_ADMIN_OPTION
                FROM mysql.role_edges
                ORDER BY grantee, role_name
                """;
        List<org.eclipse.daanse.sql.jdbc.api.schema.RoleMembership> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql);
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                result.add(new org.eclipse.daanse.sql.jdbc.record.schema.RoleMembershipRecord(
                        rs.getString("grantee"), rs.getString("role_name"),
                        Optional.empty(),
                        Optional.of("Y".equalsIgnoreCase(rs.getString("WITH_ADMIN_OPTION")) ? "YES" : "NO")));
            }
        } catch (SQLException e) {
            // a server before MySQL 8.0 has no roles, and no role_edges either
            if (!PassedOver.noSuchTable(e)) {
                PassedOver.warn(LOGGER, "role memberships", "the roles its users and roles hold", e);
            }
            return Optional.empty();
        }
        return Optional.of(List.copyOf(result));
    }

    @Override
    public Optional<List<org.eclipse.daanse.sql.jdbc.api.schema.DatabasePrincipal>> getAllPrincipals(Connection connection)
            throws SQLException {
        // MySQL keeps no structural user/role distinction ("little to
        // distinguish them") — every principal reports KIND_UNKNOWN.
        if (scope == MetadataScope.USER) {
            Set<String> names = new LinkedHashSet<>();
            names.add(MySqlGrants.currentUser(connection));
            applicableRoles(connection).forEach(role -> names.add(role.role()));
            return Optional.of(names.stream()
                    .map(name -> (DatabasePrincipal) new DatabasePrincipalRecord(name, DatabasePrincipal.KIND_UNKNOWN))
                    .toList());
        }
        // mysql.user needs privileges on the mysql schema.
        String sql = "SELECT user FROM mysql.user ORDER BY user";
        List<org.eclipse.daanse.sql.jdbc.api.schema.DatabasePrincipal> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql);
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                result.add(new org.eclipse.daanse.sql.jdbc.record.schema.DatabasePrincipalRecord(rs.getString("user"),
                        org.eclipse.daanse.sql.jdbc.api.schema.DatabasePrincipal.KIND_UNKNOWN));
            }
        } catch (SQLException e) {
            PassedOver.warn(LOGGER, "users and roles", "its users and roles", e);
            return Optional.empty();
        }
        return Optional.of(List.copyOf(result));
    }

    /** The roles granted to the user, also those granted to its roles; none where the server keeps none. */
    private static List<RoleMembership> applicableRoles(Connection connection) throws SQLException {
        return hasRoles(connection) ? MySqlGrants.applicableRoles(connection) : List.of();
    }
}

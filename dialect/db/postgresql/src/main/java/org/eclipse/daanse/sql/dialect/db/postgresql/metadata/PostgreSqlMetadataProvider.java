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
package org.eclipse.daanse.sql.dialect.db.postgresql.metadata;

import java.sql.Connection;
import java.sql.JDBCType;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.daanse.sql.dialect.db.common.metadata.DriverMetadata;
import org.eclipse.daanse.sql.dialect.db.common.metadata.PassedOver;
import org.eclipse.daanse.sql.dialect.db.common.metadata.SystemSchemas;
import org.eclipse.daanse.sql.jdbc.api.MetadataProvider;
import org.eclipse.daanse.sql.jdbc.api.MetadataScope;
import org.eclipse.daanse.sql.jdbc.api.meta.IndexInfo;
import org.eclipse.daanse.sql.jdbc.api.meta.IndexInfoItem;
import org.eclipse.daanse.sql.jdbc.api.schema.CheckConstraint;
import org.eclipse.daanse.sql.jdbc.api.schema.ColumnPrivilege;
import org.eclipse.daanse.sql.model.schema.CatalogReference;
import org.eclipse.daanse.sql.model.schema.ColumnDefinition;
import org.eclipse.daanse.sql.model.schema.ColumnReference;
import org.eclipse.daanse.sql.jdbc.api.schema.Function;
import org.eclipse.daanse.sql.jdbc.api.schema.FunctionColumn;
import org.eclipse.daanse.sql.jdbc.api.schema.FunctionReference;
import org.eclipse.daanse.sql.jdbc.api.schema.ImportedKey;
import org.eclipse.daanse.sql.jdbc.api.schema.MaterializedView;
import org.eclipse.daanse.sql.jdbc.api.schema.Partition;
import org.eclipse.daanse.sql.jdbc.api.schema.PartitionMethod;
import org.eclipse.daanse.sql.model.schema.PrimaryKey;
import org.eclipse.daanse.sql.jdbc.api.schema.Procedure;
import org.eclipse.daanse.sql.jdbc.api.schema.ProcedureColumn;
import org.eclipse.daanse.sql.jdbc.api.schema.ProcedureReference;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.jdbc.api.schema.Sequence;
import org.eclipse.daanse.sql.jdbc.api.schema.SequenceReference;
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
import org.eclipse.daanse.sql.jdbc.record.schema.MaterializedViewRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.PartitionRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.PrimaryKeyRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ProcedureColumnRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ProcedureRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.SequenceRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.TablePrivilegeRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.TriggerRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.UniqueConstraintRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.UserDefinedTypeRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ViewDefinitionRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The PostgreSql system-catalog reader — the {@link MetadataProvider} overrides extracted 1:1
 * from the SQL dialect (reading only, no spelling).
 * <p>
 * The system catalog shows every schema, relation, routine, role and access control list to every
 * user, so every connection may read in {@link MetadataScope#DATABASE}: the whole database, the
 * grants from the access control lists ({@code relacl}, {@code attacl}, {@code proacl}), the
 * memberships from {@code pg_auth_members}. {@link MetadataScope#USER} reads the same catalog with
 * the conditions {@code information_schema} applies: a schema the user may use ({@code USAGE}); in
 * it a relation the user owns, through a role or itself, or holds a right on, a routine it owns or
 * may execute, a sequence it owns or holds a right on, a type it may use; keys, constraints,
 * indexes, triggers and partitions of these relations only, a foreign key only where both its
 * tables are visible. The grants that concern the user, granted to or by a role it has or to
 * {@code PUBLIC}; the memberships of the user and of the roles it has; these roles and the user.
 * Routines may be executed by {@code PUBLIC} unless revoked, so every routine of a schema the user
 * may use is visible.
 * <p>
 * Where a relation has no access control list, it has the default one: only its owner holds a right
 * on it, and no grant is read.
 */
public class PostgreSqlMetadataProvider implements MetadataProvider {

    private static final Logger LOGGER = LoggerFactory.getLogger(PostgreSqlMetadataProvider.class);

    /**
     * A condition of the scope in a query: {@code {VISIBLE_RELATION c n}} names the aliases of
     * {@code pg_class} and {@code pg_namespace}.
     */
    private static final Pattern CONDITION = Pattern.compile("\\{([A-Z_]+)((?: [a-z_.]+)+)\\}");

    /** The rights on a relation that make it visible, as {@code information_schema.tables} has them. */
    private static final String RELATION_RIGHTS = "SELECT, INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER";

    /** The rights on a column that make its relation visible. */
    private static final String COLUMN_RIGHTS = "SELECT, INSERT, UPDATE, REFERENCES";

    private final MetadataScope scope;

    public PostgreSqlMetadataProvider() {
        this(MetadataScope.DATABASE);
    }

    public PostgreSqlMetadataProvider(MetadataScope scope) {
        this.scope = Objects.requireNonNull(scope, "scope");
    }

    @Override
    public MetadataProvider withScope(MetadataScope other) {
        return other == scope ? this : new PostgreSqlMetadataProvider(other);
    }

    @Override
    public MetadataScope scope() {
        return scope;
    }

    /**
     * {@code sql} with each condition of the scope written out: in {@link MetadataScope#DATABASE}
     * {@code TRUE}, in {@link MetadataScope#USER} what makes the object visible to the user.
     */
    private String scoped(String sql) {
        return CONDITION.matcher(sql).replaceAll(token -> Matcher
                .quoteReplacement(condition(token.group(1), token.group(2).trim().split(" "))));
    }

    private String condition(String name, String[] alias) {
        if (scope == MetadataScope.DATABASE) {
            return "TRUE";
        }
        return switch (name) {
        case "VISIBLE_SCHEMA" -> usable(alias[0]);
        case "VISIBLE_RELATION" -> "(" + usable(alias[1]) + " AND " + relationGranted(alias[0]) + ")";
        case "VISIBLE_ROUTINE" -> "(" + usable(alias[1]) + " AND (pg_has_role(" + alias[0]
                + ".proowner, 'USAGE') OR has_function_privilege(" + alias[0] + ".oid, 'EXECUTE')))";
        case "VISIBLE_SEQUENCE" -> "(" + usable(alias[1]) + " AND " + sequenceGranted(alias[0]) + ")";
        case "VISIBLE_TYPE" -> "(" + usable(alias[1]) + " AND has_type_privilege(" + alias[0]
                + ".oid, 'USAGE'))";
        // A grant concerns the user where it is granted to PUBLIC, or to or by a role the user has.
        case "CONCERNS_USER" -> "(CASE WHEN " + alias[0] + ".grantee = 0 THEN TRUE ELSE pg_has_role(" + alias[0]
                + ".grantee, 'USAGE') END OR pg_has_role(" + alias[0] + ".grantor, 'USAGE'))";
        case "HELD_ROLE" -> "pg_has_role(" + alias[0] + ", 'USAGE')";
        default -> throw new IllegalArgumentException(name);
        };
    }

    private static String usable(String namespace) {
        return "has_schema_privilege(" + namespace + ".oid, 'USAGE')";
    }

    private static String relationGranted(String relation) {
        return "(pg_has_role(" + relation + ".relowner, 'USAGE') OR has_table_privilege(" + relation + ".oid, '"
                + RELATION_RIGHTS + "') OR has_any_column_privilege(" + relation + ".oid, '" + COLUMN_RIGHTS
                + "'))";
    }

    /**
     * A sequence the user owns or holds a right on. {@code has_sequence_privilege} fails on any other
     * relation, and the planner may test the condition before a join narrows the rows to sequences.
     */
    private static String sequenceGranted(String sequence) {
        return "(pg_has_role(" + sequence + ".relowner, 'USAGE') OR CASE WHEN " + sequence
                + ".relkind = 'S' THEN has_sequence_privilege(" + sequence
                + ".oid, 'SELECT, UPDATE, USAGE') ELSE FALSE END)";
    }

    /**
     * The information schema and the schemas whose name begins with {@code pg_}, which PostgreSQL
     * reserves for itself: the catalog, the TOAST tables, and the temporary schemas of the sessions.
     */
    @Override
    public Set<String> getSystemSchemas(Connection connection) throws SQLException {
        return SystemSchemas.read(connection, """
                SELECT nspname FROM pg_catalog.pg_namespace
                WHERE left(nspname, 3) = 'pg_' OR nspname = 'information_schema'
                """);
    }

    @Override
    public Optional<List<SchemaReference>> getAllSchemas(Connection connection, String catalog)
            throws SQLException {
        // As the JDBC driver lists them: without the schemas of the temporary objects of other sessions.
        String sql = scoped("""
                SELECT n.nspname, current_database() AS catalog_name
                FROM pg_namespace n
                WHERE n.nspname <> 'pg_toast'
                    AND (n.nspname !~ '^pg_temp_' OR n.nspname = (pg_catalog.current_schemas(true))[1])
                    AND (n.nspname !~ '^pg_toast_temp_'
                        OR n.nspname = replace((pg_catalog.current_schemas(true))[1], 'pg_temp_', 'pg_toast_temp_'))
                    AND {VISIBLE_SCHEMA n}
                ORDER BY n.nspname
                """);
        List<SchemaReference> schemas = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                schemas.add(new SchemaReference(Optional.of(new CatalogReference(rs.getString("catalog_name"))),
                        rs.getString("nspname")));
            }
        }
        return Optional.of(List.copyOf(schemas));
    }

    @Override
    public Optional<List<TableDefinition>> getAllTableDefinitions(Connection connection, String catalog,
            String schemaPattern, String tableNamePattern, String[] types) throws SQLException {
        // The driver reads the system catalog, which shows every relation: USER keeps those the user
        // may see.
        if (scope == MetadataScope.DATABASE) {
            return Optional.empty();
        }
        Set<String> visible = visibleRelations(connection, schemaPattern);
        return Optional.of(DriverMetadata
                .tables(connection, catalog, schemaPattern, tableNamePattern, types, (s, t, c) -> null).stream()
                .filter(table -> visible.contains(key(table.table()))).toList());
    }

    @Override
    public Optional<List<ColumnDefinition>> getAllColumnDefinitions(Connection connection, String catalog,
            String schemaPattern, String tableNamePattern, String columnNamePattern) throws SQLException {
        if (scope == MetadataScope.DATABASE) {
            return Optional.empty();
        }
        Set<String> visible = visibleRelations(connection, schemaPattern);
        return Optional.of(DriverMetadata
                .columns(connection, this, catalog, schemaPattern, tableNamePattern, columnNamePattern,
                        (s, t, c) -> null)
                .stream().filter(column -> column.column().table().map(t -> visible.contains(key(t))).orElse(false))
                .toList());
    }

    /**
     * The relations the user may see: a table, view, materialized view or foreign table it owns or
     * holds a right on, an index of such a table, a sequence it owns or holds a right on, a composite
     * type it may use.
     */
    private static Set<String> visibleRelations(Connection connection, String schemaPattern) throws SQLException {
        String sql = """
                SELECT n.nspname, c.relname
                FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                LEFT JOIN pg_index ix ON ix.indexrelid = c.oid
                LEFT JOIN pg_class t ON t.oid = ix.indrelid
                WHERE n.nspname LIKE ? AND %s AND CASE
                    WHEN c.relkind IN ('i', 'I') THEN %s
                    WHEN c.relkind = 'S' THEN %s
                    WHEN c.relkind = 'c' THEN has_type_privilege(c.reltype, 'USAGE')
                    ELSE %s
                END
                """.formatted(usable("n"), relationGranted("t"), sequenceGranted("c"), relationGranted("c"));
        Set<String> visible = new HashSet<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schemaPattern == null ? "%" : schemaPattern);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    visible.add(rs.getString("nspname") + "\u0001" + rs.getString("relname"));
                }
            }
        }
        return visible;
    }

    private static String key(TableReference table) {
        return table.schema().map(SchemaReference::name).orElse("") + "\u0001" + table.name();
    }


    @Override
    public List<Trigger> getAllTriggers(Connection connection, String catalog, String schema) throws SQLException {
        String sql = """
                SELECT t.tgname AS trigger_name, c.relname AS table_name, n.nspname AS schema_name,
                        pg_get_triggerdef(t.oid) AS definition,
                        t.tgtype AS tgtype,
                        p.prosrc AS proc_body
                FROM pg_trigger t
                JOIN pg_class c ON c.oid = t.tgrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                LEFT JOIN pg_proc p ON p.oid = t.tgfoid
                WHERE NOT t.tgisinternal AND n.nspname = ? AND {VISIBLE_RELATION c n}
                ORDER BY c.relname, t.tgname
                """;
        String schemaName = resolveSchema(schema, connection);
        List<Trigger> triggers = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql))) {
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
                SELECT t.tgname AS trigger_name, c.relname AS table_name, n.nspname AS schema_name,
                        pg_get_triggerdef(t.oid) AS definition,
                        t.tgtype AS tgtype,
                        p.prosrc AS proc_body
                FROM pg_trigger t
                JOIN pg_class c ON c.oid = t.tgrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                LEFT JOIN pg_proc p ON p.oid = t.tgfoid
                WHERE NOT t.tgisinternal AND n.nspname = ? AND c.relname = ? AND {VISIBLE_RELATION c n}
                ORDER BY t.tgname
                """;
        String schemaName = resolveSchema(schema, connection);
        List<Trigger> triggers = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql))) {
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
        // pg_sequence, not information_schema.sequences, which shows only the sequences the reader
        // owns or holds a right on.
        String sql = """
                SELECT c.relname AS sequence_name, s.seqstart AS start_value, s.seqincrement AS increment,
                        s.seqmin AS minimum_value, s.seqmax AS maximum_value,
                        CASE WHEN s.seqcycle THEN 'YES' ELSE 'NO' END AS cycle_option,
                        format_type(s.seqtypid, NULL) AS data_type
                FROM pg_sequence s
                JOIN pg_class c ON c.oid = s.seqrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = ? AND {VISIBLE_SEQUENCE c n}
                ORDER BY c.relname
                """;
        String schemaName = resolveSchema(schema, connection);
        List<Sequence> sequences = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql))) {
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
                    String cycleOption = rs.getString("cycle_option");
                    boolean cycle = "YES".equalsIgnoreCase(cycleOption);
                    String dataType = rs.getString("data_type");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));

                    sequences.add(new SequenceRecord(new SequenceReference(oSchema, name), startValue, increment,
                            oMinValue, oMaxValue, cycle, Optional.empty(), Optional.ofNullable(dataType)));
                }
            }
        }
        return List.copyOf(sequences);
    }


    @Override
    public List<Partition> getAllPartitions(Connection connection, String catalog, String schema) throws SQLException {
        // PostgreSQL declarative partitioning (10+): pg_inherits links each partition
        // to its
        // partitioned parent; pg_partitioned_table.partstrat carries the strategy
        // ('r' RANGE / 'l' LIST / 'h' HASH); pg_get_expr(relpartbound) returns the
        // bound expression
        // ("FOR VALUES FROM (...) TO (...)" or "FOR VALUES IN (...)" or "FOR VALUES
        // WITH (...)").
        // pg_get_partkeydef returns the partition key like "RANGE (year)".
        String sql = """
                SELECT p.relname AS parent_table,
                        c.relname AS partition_name,
                        pt.partstrat AS strategy,
                        pg_get_expr(c.relpartbound, c.oid) AS bound,
                        c.reltuples::bigint AS row_count,
                        pg_get_partkeydef(p.oid) AS keydef
                FROM pg_inherits i
                JOIN pg_class c ON c.oid = i.inhrelid
                JOIN pg_class p ON p.oid = i.inhparent
                JOIN pg_partitioned_table pt ON pt.partrelid = p.oid
                JOIN pg_namespace np ON np.oid = p.relnamespace
                WHERE np.nspname = ? AND {VISIBLE_RELATION p np}
                ORDER BY p.relname, c.relname
                """;
        String schemaName = resolveSchema(schema, connection);
        List<Partition> partitions = new ArrayList<>();
        Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql))) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String parentTable = rs.getString("parent_table");
                    String partitionName = rs.getString("partition_name");
                    String strategy = rs.getString("strategy");
                    String bound = rs.getString("bound");
                    long rowCount = rs.getLong("row_count");
                    String keydef = rs.getString("keydef");

                    PartitionMethod method = mapPartitionStrategy(strategy);
                    String expression = extractPartitionKey(keydef);

                    TableReference tableRef = new TableReference(oSchema, parentTable);
                    partitions.add(new PartitionRecord(partitionName, tableRef, Optional.empty(),   // PostgreSQL has no
                                                                                                    // native ordinal
                                                                                                    // position
                            method, expression == null ? Optional.empty() : Optional.of(expression),
                            bound == null ? Optional.empty() : Optional.of(bound),
                            rs.wasNull() ? Optional.empty() : Optional.of(rowCount), Optional.empty(), Optional.empty(),
                            Optional.empty()));
                }
            }
        } catch (SQLException e) {
            // pg_partitioned_table exists from PostgreSQL 10; older servers return no rows
            // but should not error. Catch defensively for ancient or non-PostgreSQL
            // impostors.
            PassedOver.warn(LOGGER, "partitions", schemaName, "the partitions of its tables", e);
            return List.of();
        }
        return List.copyOf(partitions);
    }


    private static PartitionMethod mapPartitionStrategy(String partstrat) {
        if (partstrat == null || partstrat.isEmpty()) {
            return PartitionMethod.OTHER;
        }
        return switch (partstrat.charAt(0)) {
        case 'r' -> PartitionMethod.RANGE;
        case 'l' -> PartitionMethod.LIST;
        case 'h' -> PartitionMethod.HASH;
        default -> PartitionMethod.OTHER;
        };
    }


    private static String extractPartitionKey(String keydef) {
        if (keydef == null) {
            return null;
        }
        int paren = keydef.indexOf('(');
        if (paren < 0 || !keydef.endsWith(")")) {
            return keydef;
        }
        return keydef.substring(paren + 1, keydef.length() - 1).trim();
    }


    @Override
    public List<CheckConstraint> getAllCheckConstraints(Connection connection, String catalog, String schema)
            throws SQLException {
        String sql = """
                SELECT con.conname, c.relname, pg_get_constraintdef(con.oid) AS check_clause
                FROM pg_constraint con
                JOIN pg_class c ON c.oid = con.conrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE con.contype = 'c' AND n.nspname = ? AND {VISIBLE_RELATION c n}
                ORDER BY c.relname, con.conname
                """;
        String schemaName = resolveSchema(schema, connection);
        List<CheckConstraint> constraints = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql))) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String constraintName = rs.getString("conname");
                    String tableName = rs.getString("relname");
                    String checkClause = rs.getString("check_clause");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                    TableReference tableRef = new TableReference(oSchema, tableName);

                    constraints.add(new CheckConstraintRecord(constraintName, tableRef, checkClause));
                }
            }
        }
        return List.copyOf(constraints);
    }


    @Override
    public List<CheckConstraint> getCheckConstraints(Connection connection, String catalog, String schema,
            String tableName) throws SQLException {
        String sql = """
                SELECT con.conname, c.relname, pg_get_constraintdef(con.oid) AS check_clause
                FROM pg_constraint con
                JOIN pg_class c ON c.oid = con.conrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE con.contype = 'c' AND n.nspname = ? AND c.relname = ? AND {VISIBLE_RELATION c n}
                ORDER BY con.conname
                """;
        String schemaName = resolveSchema(schema, connection);
        List<CheckConstraint> constraints = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql))) {
            ps.setString(1, schemaName);
            ps.setString(2, tableName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String constraintName = rs.getString("conname");
                    String checkClause = rs.getString("check_clause");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                    TableReference tableRef = new TableReference(oSchema, tableName);

                    constraints.add(new CheckConstraintRecord(constraintName, tableRef, checkClause));
                }
            }
        }
        return List.copyOf(constraints);
    }


    @Override
    public List<UniqueConstraint> getAllUniqueConstraints(Connection connection, String catalog, String schema)
            throws SQLException {
        String sql = """
                SELECT con.conname, c.relname, a.attname, array_position(con.conkey, a.attnum) AS ordinal
                FROM pg_constraint con
                JOIN pg_class c ON c.oid = con.conrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                JOIN pg_attribute a ON a.attrelid = con.conrelid AND a.attnum = ANY(con.conkey)
                WHERE con.contype = 'u' AND n.nspname = ? AND {VISIBLE_RELATION c n}
                ORDER BY c.relname, con.conname, ordinal
                """;
        return readUniqueConstraints(connection, sql, schema, null);
    }


    @Override
    public List<UniqueConstraint> getUniqueConstraints(Connection connection, String catalog, String schema,
            String tableName) throws SQLException {
        String sql = """
                SELECT con.conname, c.relname, a.attname, array_position(con.conkey, a.attnum) AS ordinal
                FROM pg_constraint con
                JOIN pg_class c ON c.oid = con.conrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                JOIN pg_attribute a ON a.attrelid = con.conrelid AND a.attnum = ANY(con.conkey)
                WHERE con.contype = 'u' AND n.nspname = ? AND c.relname = ? AND {VISIBLE_RELATION c n}
                ORDER BY con.conname, ordinal
                """;
        return readUniqueConstraints(connection, sql, schema, tableName);
    }


    @Override
    public Optional<List<PrimaryKey>> getAllPrimaryKeys(Connection connection, String catalog, String schema)
            throws SQLException {
        String sql = """
                SELECT con.conname, c.relname, a.attname, array_position(con.conkey, a.attnum) AS ordinal
                FROM pg_constraint con
                JOIN pg_class c ON c.oid = con.conrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                JOIN pg_attribute a ON a.attrelid = con.conrelid AND a.attnum = ANY(con.conkey)
                WHERE con.contype = 'p' AND n.nspname = ? AND {VISIBLE_RELATION c n}
                ORDER BY c.relname, ordinal
                """;
        String schemaName = resolveSchema(schema, connection);
        Map<String, PkBuilder> pkMap = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql))) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String constraintName = rs.getString("conname");
                    String tableName = rs.getString("relname");
                    String columnName = rs.getString("attname");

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
                SELECT con.conname AS fk_name, fk_n.nspname AS fk_schema, fk_class.relname AS fk_table,
                        fk_att.attname AS fk_column, pk_n.nspname AS pk_schema, pk_class.relname AS pk_table,
                        pk_att.attname AS pk_column,
                        cols.ord AS key_seq, con.confdeltype AS delete_rule, con.confupdtype AS update_rule,
                        con.condeferrable AS is_deferrable, con.condeferred AS is_deferred
                FROM pg_constraint con
                JOIN pg_class fk_class ON fk_class.oid = con.conrelid
                JOIN pg_namespace fk_n ON fk_n.oid = fk_class.relnamespace
                JOIN pg_class pk_class ON pk_class.oid = con.confrelid
                JOIN pg_namespace pk_n ON pk_n.oid = pk_class.relnamespace
                JOIN LATERAL unnest(con.conkey, con.confkey) WITH ORDINALITY AS cols(fk_attnum, pk_attnum, ord) ON TRUE
                JOIN pg_attribute fk_att ON fk_att.attrelid = con.conrelid AND fk_att.attnum = cols.fk_attnum
                JOIN pg_attribute pk_att ON pk_att.attrelid = con.confrelid AND pk_att.attnum = cols.pk_attnum
                WHERE con.contype = 'f' AND fk_n.nspname = ?
                        AND {VISIBLE_RELATION fk_class fk_n} AND {VISIBLE_RELATION pk_class pk_n}
                ORDER BY fk_class.relname, con.conname, cols.ord
                """;
        String schemaName = resolveSchema(schema, connection);
        List<ImportedKey> importedKeys = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql))) {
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
        // Symmetric to getAllImportedKeys: filter by the namespace of the REFERENCED
        // (PK-side) table.
        String sql = """
                SELECT con.conname AS fk_name, fk_n.nspname AS fk_schema, fk_class.relname AS fk_table,
                        fk_att.attname AS fk_column, pk_n.nspname AS pk_schema, pk_class.relname AS pk_table,
                        pk_att.attname AS pk_column,
                        cols.ord AS key_seq, con.confdeltype AS delete_rule, con.confupdtype AS update_rule,
                        con.condeferrable AS is_deferrable, con.condeferred AS is_deferred
                FROM pg_constraint con
                JOIN pg_class fk_class ON fk_class.oid = con.conrelid
                JOIN pg_namespace fk_n ON fk_n.oid = fk_class.relnamespace
                JOIN pg_class pk_class ON pk_class.oid = con.confrelid
                JOIN pg_namespace pk_n ON pk_n.oid = pk_class.relnamespace
                JOIN LATERAL unnest(con.conkey, con.confkey) WITH ORDINALITY AS cols(fk_attnum, pk_attnum, ord) ON TRUE
                JOIN pg_attribute fk_att ON fk_att.attrelid = con.conrelid AND fk_att.attnum = cols.fk_attnum
                JOIN pg_attribute pk_att ON pk_att.attrelid = con.confrelid AND pk_att.attnum = cols.pk_attnum
                WHERE con.contype = 'f' AND pk_n.nspname = ?
                        AND {VISIBLE_RELATION fk_class fk_n} AND {VISIBLE_RELATION pk_class pk_n}
                ORDER BY pk_class.relname, con.conname, cols.ord
                """;
        String schemaName = resolveSchema(schema, connection);
        List<ImportedKey> exportedKeys = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql))) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    exportedKeys.add(readImportedKey(rs));
                }
            }
        }
        return Optional.of(List.copyOf(exportedKeys));
    }


    @Override
    public Optional<List<IndexInfo>> getAllIndexInfo(Connection connection, String catalog, String schema)
            throws SQLException {
        String sql = """
                SELECT c.relname AS table_name, i_class.relname AS index_name,
                        a.attname AS column_name, array_position(ix.indkey, a.attnum) AS ordinal,
                        ix.indisunique AS is_unique,
                        am.amname AS index_type,
                        (ix.indoption[array_position(ix.indkey, a.attnum)] & 1) = 1 AS is_desc,
                        pg_get_expr(ix.indpred, ix.indrelid) AS filter_condition
                FROM pg_index ix
                JOIN pg_class c ON c.oid = ix.indrelid
                JOIN pg_class i_class ON i_class.oid = ix.indexrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                JOIN pg_am am ON am.oid = i_class.relam
                JOIN pg_attribute a ON a.attrelid = c.oid AND a.attnum = ANY(ix.indkey)
                WHERE n.nspname = ? AND NOT ix.indisprimary AND {VISIBLE_RELATION c n}
                ORDER BY c.relname, i_class.relname, ordinal
                """;
        String schemaName = resolveSchema(schema, connection);
        Map<String, List<IndexInfoItem>> tableIndexes = new LinkedHashMap<>();
        Map<String, TableReference> tableRefs = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql))) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String tableName = rs.getString("table_name");
                    String indexName = rs.getString("index_name");
                    String columnName = rs.getString("column_name");
                    int ordinal = rs.getInt("ordinal");
                    boolean isUnique = rs.getBoolean("is_unique");
                    String indexType = rs.getString("index_type");
                    boolean isDesc = rs.getBoolean("is_desc");
                    boolean noSortOrder = rs.wasNull();
                    String filterCondition = rs.getString("filter_condition");

                    IndexInfoItem.IndexType mappedType = mapPgIndexType(indexType);
                    // Only ordered access methods (btree) have a sort direction.
                    Optional<Boolean> ascending = "btree".equals(indexType) && !noSortOrder ? Optional.of(!isDesc)
                            : Optional.empty();

                    TableReference tableRef = tableRefs.computeIfAbsent(tableName, k -> {
                        Optional<SchemaReference> oSchema = Optional
                                .of(new SchemaReference(Optional.empty(), schemaName));
                        return new TableReference(oSchema, k);
                    });

                    Optional<ColumnReference> colRef = Optional.ofNullable(columnName)
                            .map(cn -> new ColumnReference(Optional.of(tableRef), cn));

                    IndexInfoItem item = new IndexInfoItemRecord(Optional.ofNullable(indexName), mappedType, colRef,
                            ordinal, ascending, 0L, 0L, Optional.ofNullable(filterCondition), isUnique);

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


    private static IndexInfoItem.IndexType mapPgIndexType(String amname) {
        if (amname == null) {
            return IndexInfoItem.IndexType.TABLE_INDEX_OTHER;
        }
        return switch (amname.toLowerCase()) {
        case "hash" -> IndexInfoItem.IndexType.TABLE_INDEX_HASHED;
        default -> IndexInfoItem.IndexType.TABLE_INDEX_OTHER;
        };
    }


    @Override
    public List<ViewDefinition> getAllViewDefinitions(Connection connection, String catalog, String schema)
            throws SQLException {
        String sql = """
                SELECT c.relname, pg_get_viewdef(c.oid, true) AS view_body
                FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE c.relkind = 'v' AND n.nspname = ? AND {VISIBLE_RELATION c n}
                ORDER BY c.relname
                """;
        String schemaName = resolveSchema(schema, connection);
        List<ViewDefinition> views = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql))) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String viewName = rs.getString("relname");
                    String viewBody = rs.getString("view_body");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                    TableReference viewRef = new TableReference(oSchema, viewName, "VIEW");

                    views.add(new ViewDefinitionRecord(viewRef, Optional.ofNullable(viewBody), Optional.empty()));
                }
            }
        }
        return List.copyOf(views);
    }


    @Override
    public List<MaterializedView> getAllMaterializedViews(Connection connection, String catalog, String schema)
            throws SQLException {
        // pg_class.relkind = 'm' identifies materialized views. pg_get_viewdef works on
        // matview OIDs just as it does on view OIDs. PostgreSQL has no explicit refresh
        // mode (always manual REFRESH MATERIALIZED VIEW) and does not track last
        // refresh.
        String sql = """
                SELECT c.relname, pg_get_viewdef(c.oid, true) AS view_body
                FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE c.relkind = 'm' AND n.nspname = ? AND {VISIBLE_RELATION c n}
                ORDER BY c.relname
                """;
        String schemaName = resolveSchema(schema, connection);
        List<MaterializedView> mviews = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql))) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString("relname");
                    String body = rs.getString("view_body");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                    TableReference viewRef = new TableReference(oSchema, name, "MATERIALIZED VIEW");

                    mviews.add(new MaterializedViewRecord(viewRef, Optional.ofNullable(body), Optional.empty(),
                            Optional.empty(), Optional.empty()));
                }
            }
        }
        return List.copyOf(mviews);
    }


    /**
     * The procedures of a schema with their parameters. The specific name is the one
     * {@code information_schema.routines} and the JDBC driver give, the name and the routine's oid
     * ({@code f_total_16384}): it tells overloads apart.
     */
    @Override
    public List<Procedure> getAllProcedures(Connection connection, String catalog, String schema) throws SQLException {
        String sql = """
                SELECT p.proname AS routine_name, p.proname || '_' || p.oid AS specific_name,
                        d.description AS remarks, p.prosrc AS body, l.lanname AS language,
                        pg_get_functiondef(p.oid) AS full_def
                FROM pg_proc p
                JOIN pg_namespace n ON n.oid = p.pronamespace
                JOIN pg_language l ON l.oid = p.prolang
                LEFT JOIN pg_description d ON d.objoid = p.oid AND d.classoid = 'pg_proc'::regclass
                WHERE n.nspname = ? AND p.prokind = 'p' AND {VISIBLE_ROUTINE p n}
                ORDER BY p.proname
                """;
        String schemaName = resolveSchema(schema, connection);
        List<Procedure> procedures = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql))) {
            Map<String, List<PgParameter>> parameters = loadParameters(connection, schemaName, "p");
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String routineName = rs.getString("routine_name");
                    String specificName = rs.getString("specific_name");
                    String remarks = rs.getString("remarks");
                    String body = rs.getString("body");
                    String fullDef = rs.getString("full_def");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                    List<ProcedureColumn> columns = parameters.getOrDefault(specificName, List.of()).stream()
                            .map(PgParameter::procedureColumn).toList();

                    procedures.add(new ProcedureRecord(new ProcedureReference(oSchema, routineName, specificName),
                            Procedure.ProcedureType.NO_RESULT, Optional.ofNullable(remarks), columns,
                            Optional.ofNullable(body), Optional.ofNullable(fullDef), Optional.empty(),
                            Optional.ofNullable(rs.getString("language"))));
                }
            }
        } catch (SQLException e) {
            // prokind = 'p' requires PostgreSQL 11+, which brought the procedures: an older server has none
            if (e.getMessage() != null && e.getMessage().contains("prokind")) {
                LOGGER.debug("procedures: none before PostgreSQL 11 ({})", e.getMessage());
                return List.of();
            }
            throw e;
        }
        return List.copyOf(procedures);
    }


    /**
     * The functions of a schema with their parameters; the columns of a {@code RETURNS TABLE} are
     * {@link FunctionColumn.ColumnType#RESULT}. The specific name is the one
     * {@code information_schema.routines} and the JDBC driver give, the name and the routine's oid
     * ({@code f_total_16384}): it tells overloads apart.
     */
    @Override
    public List<Function> getAllFunctions(Connection connection, String catalog, String schema) throws SQLException {
        String sql = """
                SELECT p.proname AS routine_name, p.proname || '_' || p.oid AS specific_name,
                        d.description AS remarks, p.prosrc AS body, l.lanname AS language,
                        pg_get_functiondef(p.oid) AS full_def,
                        CASE WHEN p.proretset THEN 'TABLE' ELSE 'SCALAR' END AS return_type
                FROM pg_proc p
                JOIN pg_namespace n ON n.oid = p.pronamespace
                JOIN pg_language l ON l.oid = p.prolang
                LEFT JOIN pg_description d ON d.objoid = p.oid AND d.classoid = 'pg_proc'::regclass
                WHERE n.nspname = ? AND p.prokind = 'f' AND {VISIBLE_ROUTINE p n}
                ORDER BY p.proname
                """;
        String schemaName = resolveSchema(schema, connection);
        List<Function> functions = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql))) {
            Map<String, List<PgParameter>> parameters = loadParameters(connection, schemaName, "f");
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String routineName = rs.getString("routine_name");
                    String specificName = rs.getString("specific_name");
                    String remarks = rs.getString("remarks");
                    String body = rs.getString("body");
                    String fullDef = rs.getString("full_def");
                    String returnType = rs.getString("return_type");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));

                    Function.FunctionType funcType = "TABLE".equals(returnType) ? Function.FunctionType.RETURNS_TABLE
                            : Function.FunctionType.NO_TABLE;

                    List<FunctionColumn> columns = parameters.getOrDefault(specificName, List.of()).stream()
                            .map(PgParameter::functionColumn).toList();

                    functions.add(new FunctionRecord(new FunctionReference(oSchema, routineName, specificName),
                            funcType, Optional.ofNullable(remarks), columns, Optional.ofNullable(body),
                            Optional.ofNullable(fullDef), Optional.empty(), Optional.ofNullable(rs.getString("language"))));
                }
            }
        } catch (SQLException e) {
            // prokind = 'f' requires PostgreSQL 11+
            if (e.getMessage() != null && e.getMessage().contains("prokind")) {
                PassedOver.warn(LOGGER, "functions", schemaName, "its functions, read only from PostgreSQL 11 on", e);
                return List.of();
            }
            throw e;
        }
        return List.copyOf(functions);
    }


    /**
     * The parameters of the routines of one kind ({@code f} function, {@code p} procedure) in a
     * schema, by specific name, in their order: one row for each type of
     * {@code proallargtypes}, which also holds the {@code OUT} parameters and the columns of a
     * {@code RETURNS TABLE}, or of {@code proargtypes} where all are {@code IN}. A parameter
     * without a name has the empty one.
     */
    private Map<String, List<PgParameter>> loadParameters(Connection connection, String schemaName,
            String kind) throws SQLException {
        String sql = """
                SELECT p.proname || '_' || p.oid AS specific_name, a.ord,
                        p.proargnames[a.ord] AS parameter_name, p.proargmodes[a.ord] AS parameter_mode,
                        t.typname, t.typcategory
                FROM pg_proc p
                JOIN pg_namespace n ON n.oid = p.pronamespace
                CROSS JOIN LATERAL unnest(COALESCE(p.proallargtypes, p.proargtypes::oid[]))
                        WITH ORDINALITY AS a(type_oid, ord)
                JOIN pg_type t ON t.oid = a.type_oid
                WHERE n.nspname = ? AND p.prokind = ? AND {VISIBLE_ROUTINE p n}
                ORDER BY p.oid, a.ord
                """;
        Map<String, List<PgParameter>> result = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql))) {
            ps.setString(1, schemaName);
            ps.setString(2, kind);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString("parameter_name");
                    result.computeIfAbsent(rs.getString("specific_name"), k -> new ArrayList<>())
                            .add(new PgParameter(name == null ? "" : name, rs.getString("parameter_mode"),
                                    rs.getString("typname"), mapPgJdbcType(rs.getString("typname"),
                                            rs.getString("typcategory")),
                                    rs.getInt("ord")));
                }
            }
        }
        return result;
    }

    /**
     * A routine's parameter as {@code pg_proc} keeps it. The mode is {@code i} (or none) for
     * {@code IN}, {@code o} {@code OUT}, {@code b} {@code INOUT}, {@code v} {@code VARIADIC}, an
     * {@code IN} parameter taking any number of values, and {@code t} a column of a
     * {@code RETURNS TABLE}. A routine keeps no precision or scale of its parameters' types.
     */
    private record PgParameter(String name, String mode, String typeName, JDBCType dataType, int position) {

        FunctionColumn functionColumn() {
            FunctionColumn.ColumnType type = switch (mode == null ? "i" : mode) {
            case "o" -> FunctionColumn.ColumnType.OUT;
            case "b" -> FunctionColumn.ColumnType.INOUT;
            case "t" -> FunctionColumn.ColumnType.RESULT;
            default -> FunctionColumn.ColumnType.IN;
            };
            return new FunctionColumnRecord(name, type, dataType, typeName, OptionalInt.empty(), OptionalInt.empty(),
                    OptionalInt.of(10), FunctionColumn.Nullability.UNKNOWN, Optional.empty(), OptionalInt.empty(),
                    position);
        }

        ProcedureColumn procedureColumn() {
            ProcedureColumn.ColumnType type = switch (mode == null ? "i" : mode) {
            case "o" -> ProcedureColumn.ColumnType.OUT;
            case "b" -> ProcedureColumn.ColumnType.INOUT;
            case "t" -> ProcedureColumn.ColumnType.RESULT;
            default -> ProcedureColumn.ColumnType.IN;
            };
            return new ProcedureColumnRecord(name, type, dataType, typeName, OptionalInt.empty(),
                    OptionalInt.empty(), OptionalInt.of(10), ProcedureColumn.Nullability.UNKNOWN, Optional.empty(),
                    Optional.empty(), position);
        }
    }

    /**
     * The JDBC type of a PostgreSQL type, by its name in {@code pg_type}, as the JDBC driver reports
     * it for a column: {@code bool} is {@code BIT}, a time or timestamp with time zone is a plain
     * {@code TIME} or {@code TIMESTAMP}, an array is an {@code ARRAY}.
     */
    private static JDBCType mapPgJdbcType(String typname, String typcategory) {
        if ("A".equals(typcategory)) {
            return JDBCType.ARRAY;
        }
        if (typname == null) {
            return JDBCType.OTHER;
        }
        return switch (typname) {
        case "int2" -> JDBCType.SMALLINT;
        case "int4" -> JDBCType.INTEGER;
        case "int8" -> JDBCType.BIGINT;
        case "numeric" -> JDBCType.NUMERIC;
        case "float4" -> JDBCType.REAL;
        case "float8" -> JDBCType.DOUBLE;
        case "bool" -> JDBCType.BIT;
        case "varchar", "text", "name" -> JDBCType.VARCHAR;
        case "bpchar", "char" -> JDBCType.CHAR;
        case "date" -> JDBCType.DATE;
        case "time", "timetz" -> JDBCType.TIME;
        case "timestamp", "timestamptz" -> JDBCType.TIMESTAMP;
        case "bytea" -> JDBCType.BINARY;
        case "xml" -> JDBCType.SQLXML;
        default -> JDBCType.OTHER;
        };
    }


    @Override
    public List<UserDefinedType> getAllUserDefinedTypes(Connection connection, String catalog, String schema)
            throws SQLException {
        String sql = """
                SELECT t.typname AS type_name, n.nspname AS schema_name,
                        t.typtype AS type_type,
                        CASE t.typtype
                            WHEN 'c' THEN 'STRUCT'
                            WHEN 'e' THEN 'ENUM'
                            WHEN 'd' THEN 'DISTINCT'
                            ELSE 'OTHER'
                        END AS class_name,
                        obj_description(t.oid, 'pg_type') AS remarks
                FROM pg_type t
                JOIN pg_namespace n ON n.oid = t.typnamespace
                WHERE n.nspname = ? AND {VISIBLE_TYPE t n}
                    AND t.typtype IN ('c', 'e', 'd')
                    AND NOT EXISTS (SELECT 1 FROM pg_class c WHERE c.reltype = t.oid AND c.relkind IN ('r', 'v', 'm'))
                ORDER BY t.typname
                """;
        String schemaName = resolveSchema(schema, connection);
        List<UserDefinedType> types = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql))) {
            ps.setString(1, schemaName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String typeName = rs.getString("type_name");
                    String className = rs.getString("class_name");
                    String typeType = rs.getString("type_type");
                    String remarks = rs.getString("remarks");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));

                    JDBCType baseType = mapPgUdtBaseType(typeType);

                    types.add(new UserDefinedTypeRecord(new UserDefinedTypeReference(oSchema, typeName), className,
                            baseType, Optional.ofNullable(remarks)));
                }
            }
        }
        return List.copyOf(types);
    }


    private static JDBCType mapPgUdtBaseType(String typtype) {
        if (typtype == null) {
            return JDBCType.OTHER;
        }
        return switch (typtype) {
        case "c" -> JDBCType.STRUCT;
        case "e" -> JDBCType.VARCHAR;
        case "d" -> JDBCType.DISTINCT;
        default -> JDBCType.OTHER;
        };
    }


    private Trigger readTrigger(ResultSet rs, String schemaName) throws SQLException {
        String triggerName = rs.getString("trigger_name");
        String tableName = rs.getString("table_name");
        String definition = rs.getString("definition");
        int tgtype = rs.getInt("tgtype");
        // pg_get_expr(tgqual) refuses trigger WHEN clauses (OLD/NEW span two
        // relations), so the guard is carved out of pg_get_triggerdef instead.
        String whenClause = parseTriggerWhen(rs.getString("definition"));
        // pg_proc.prosrc is the procedural source of the function the trigger
        // calls — this is what callers need to reconstruct the trigger.
        String procBody = rs.getString("proc_body");

        Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
        TableReference tableRef = new TableReference(oSchema, tableName);

        TriggerTiming timing = parseTriggerTiming(definition);
        List<TriggerEvent> events = mapPgTriggerEvents(tgtype, definition);
        Optional<String> orientation = parseTriggerOrientation(definition);

        return new TriggerRecord(new TriggerReference(tableRef, triggerName), timing, events,
                Optional.ofNullable(whenClause).map(String::strip).filter(w -> !w.isEmpty()),
                Optional.ofNullable(procBody), Optional.ofNullable(definition), orientation);
    }


    /**
     * Extract the WHEN guard from a {@code pg_get_triggerdef} definition:
     * {@code ... WHEN ((expr)) EXECUTE FUNCTION ...} → {@code (expr)} without
     * the outermost parentheses; {@code null} when the trigger has no guard.
     */
    private static String parseTriggerWhen(String definition) {
        if (definition == null) {
            return null;
        }
        int when = definition.indexOf(" WHEN (");
        if (when < 0) {
            return null;
        }
        int start = when + " WHEN (".length();
        int depth = 1;
        for (int i = start; i < definition.length(); i++) {
            char c = definition.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return definition.substring(start, i).strip();
                }
            }
        }
        return null;
    }

    private static Optional<String> parseTriggerOrientation(String definition) {
        if (definition == null)
            return Optional.empty();
        String upper = definition.toUpperCase();
        if (upper.contains("FOR EACH ROW"))
            return Optional.of("ROW");
        if (upper.contains("FOR EACH STATEMENT"))
            return Optional.of("STATEMENT");
        return Optional.empty();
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

        return new ImportedKeyRecord(pkColRef, fkColRef, fkName, keySeq, mapPgReferentialAction(updateRule),
                mapPgReferentialAction(deleteRule), Optional.empty(),
                deferrability(rs.getBoolean("is_deferrable"), rs.getBoolean("is_deferred")));
    }

    /** When a key is checked, from {@code pg_constraint.condeferrable} and {@code condeferred}. */
    static ImportedKey.Deferrability deferrability(boolean deferrable, boolean deferred) {
        if (!deferrable) {
            return ImportedKey.Deferrability.NOT_DEFERRABLE;
        }
        return deferred ? ImportedKey.Deferrability.INITIALLY_DEFERRED : ImportedKey.Deferrability.INITIALLY_IMMEDIATE;
    }


    private List<UniqueConstraint> readUniqueConstraints(Connection connection, String sql, String schema,
            String tableName) throws SQLException {
        String schemaName = resolveSchema(schema, connection);
        Map<String, UcBuilder> ucMap = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql))) {
            ps.setString(1, schemaName);
            if (tableName != null) {
                ps.setString(2, tableName);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String constraintName = rs.getString("conname");
                    String table = rs.getString("relname");
                    String columnName = rs.getString("attname");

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
        return connection.getSchema() != null ? connection.getSchema() : "public";
    }


    private static TriggerTiming parseTriggerTiming(String definition) {
        if (definition == null) {
            return TriggerTiming.AFTER;
        }
        String upper = definition.toUpperCase();
        if (upper.contains("INSTEAD OF")) {
            return TriggerTiming.INSTEAD_OF;
        }
        if (upper.contains("BEFORE")) {
            return TriggerTiming.BEFORE;
        }
        return TriggerTiming.AFTER;
    }


    /**
     * Decode the {@code pg_trigger.tgtype} event bits (2 = INSERT, 8 = DELETE,
     * 16 = UPDATE); falls back to scanning the definition when no bit is set.
     */
    private static List<TriggerEvent> mapPgTriggerEvents(int tgtype, String definition) {
        List<TriggerEvent> events = new ArrayList<>();
        if ((tgtype & (1 << 2)) != 0) {
            events.add(TriggerEvent.INSERT);
        }
        if ((tgtype & (1 << 4)) != 0) {
            events.add(TriggerEvent.UPDATE);
        }
        if ((tgtype & (1 << 3)) != 0) {
            events.add(TriggerEvent.DELETE);
        }
        if (!events.isEmpty()) {
            return List.copyOf(events);
        }
        String upper = definition == null ? "" : definition.toUpperCase();
        if (upper.contains("DELETE")) {
            return List.of(TriggerEvent.DELETE);
        }
        if (upper.contains("UPDATE")) {
            return List.of(TriggerEvent.UPDATE);
        }
        return List.of(TriggerEvent.INSERT);
    }


    private static ImportedKey.ReferentialAction mapPgReferentialAction(String action) {
        if (action == null) {
            return ImportedKey.ReferentialAction.NO_ACTION;
        }
        return switch (action.toLowerCase()) {
        case "a" -> ImportedKey.ReferentialAction.NO_ACTION;
        case "r" -> ImportedKey.ReferentialAction.RESTRICT;
        case "c" -> ImportedKey.ReferentialAction.CASCADE;
        case "n" -> ImportedKey.ReferentialAction.SET_NULL;
        case "d" -> ImportedKey.ReferentialAction.SET_DEFAULT;
        default -> ImportedKey.ReferentialAction.NO_ACTION;
        };
    }


    @Override
    public Optional<List<TablePrivilege>> getAllTablePrivileges(Connection connection, String catalog,
            String schemaPattern, String tableNamePattern) throws SQLException {
        // The access control list of each table, view, materialized view and foreign table, not
        // information_schema.table_privileges, which shows only the grants to or by a role of the
        // reader.
        StringBuilder sql = new StringBuilder("""
                SELECT c.relname AS table_name, pg_get_userbyid(a.grantor) AS grantor,
                        CASE WHEN a.grantee = 0 THEN 'PUBLIC' ELSE pg_get_userbyid(a.grantee) END AS grantee,
                        a.privilege_type, CASE WHEN a.is_grantable THEN 'YES' ELSE 'NO' END AS is_grantable
                FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace, aclexplode(c.relacl) a
                WHERE n.nspname = ? AND c.relkind IN ('r', 'p', 'v', 'm', 'f')
                    AND {VISIBLE_RELATION c n} AND {CONCERNS_USER a}
                """);
        boolean hasTableFilter = tableNamePattern != null && !tableNamePattern.isBlank()
                && !"%".equals(tableNamePattern);
        if (hasTableFilter) {
            sql.append("  AND c.relname LIKE ?\n");
        }
        sql.append("ORDER BY table_name, privilege_type, grantee");

        String schemaName = resolveSchema(schemaPattern, connection);
        List<TablePrivilege> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql.toString()))) {
            ps.setString(1, schemaName);
            if (hasTableFilter) {
                ps.setString(2, tableNamePattern);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String tableName = rs.getString("table_name");
                    String grantor = rs.getString("grantor");
                    String grantee = rs.getString("grantee");
                    String privilege = rs.getString("privilege_type");
                    String isGrantable = rs.getString("is_grantable");

                    Optional<SchemaReference> oSchema = Optional.of(new SchemaReference(Optional.empty(), schemaName));
                    TableReference tableRef = new TableReference(oSchema, tableName);

                    result.add(new TablePrivilegeRecord(tableRef, Optional.ofNullable(grantor), grantee, privilege,
                            Optional.ofNullable(isGrantable)));
                }
            }
        }
        return Optional.of(List.copyOf(result));
    }


    @Override
    public Optional<List<org.eclipse.daanse.sql.jdbc.api.schema.ObjectPrivilege>> getAllObjectPrivileges(
            Connection connection, String catalog, String schema) throws SQLException {
        // ACL-based privileges on non-table objects. aclexplode() skips NULL ACLs
        // (implicit owner-only default): explicit grants are what matters.
        String schemaName = resolveSchema(schema, connection);
        List<org.eclipse.daanse.sql.jdbc.api.schema.ObjectPrivilege> result = new ArrayList<>();

        // Schema privileges are deliberately not read — support is too opaque
        // across dialects (Oracle: schema == user).
        String databaseSql = """
                SELECT d.datname AS object_name, d.datname AS specific_name, 'DATABASE' AS object_kind,
                        pg_get_userbyid(a.grantor) AS grantor,
                        CASE WHEN a.grantee = 0 THEN 'PUBLIC' ELSE pg_get_userbyid(a.grantee) END AS grantee,
                        a.privilege_type, a.is_grantable
                FROM pg_database d, aclexplode(d.datacl) a
                WHERE d.datname = current_database() AND {CONCERNS_USER a}
                """;
        readObjectPrivileges(connection, databaseSql, null, null, result);

        String routineSql = """
                SELECT p.proname AS object_name, p.proname || '_' || p.oid AS specific_name,
                        CASE WHEN p.prokind = 'p' THEN 'PROCEDURE' ELSE 'FUNCTION' END AS object_kind,
                        pg_get_userbyid(a.grantor) AS grantor,
                        CASE WHEN a.grantee = 0 THEN 'PUBLIC' ELSE pg_get_userbyid(a.grantee) END AS grantee,
                        a.privilege_type, a.is_grantable
                FROM pg_proc p
                JOIN pg_namespace n ON n.oid = p.pronamespace, aclexplode(p.proacl) a
                WHERE n.nspname = ? AND {VISIBLE_ROUTINE p n} AND {CONCERNS_USER a}
                """;
        readObjectPrivileges(connection, routineSql, schemaName, schemaName, result);

        String sequenceSql = """
                SELECT c.relname AS object_name, c.relname AS specific_name, 'SEQUENCE' AS object_kind,
                        pg_get_userbyid(a.grantor) AS grantor,
                        CASE WHEN a.grantee = 0 THEN 'PUBLIC' ELSE pg_get_userbyid(a.grantee) END AS grantee,
                        a.privilege_type, a.is_grantable
                FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace, aclexplode(c.relacl) a
                WHERE c.relkind = 'S' AND n.nspname = ? AND {VISIBLE_SEQUENCE c n} AND {CONCERNS_USER a}
                """;
        readObjectPrivileges(connection, sequenceSql, schemaName, schemaName, result);

        return Optional.of(List.copyOf(result));
    }


    private void readObjectPrivileges(Connection connection, String sql, String parameter,
            String schemaName, List<org.eclipse.daanse.sql.jdbc.api.schema.ObjectPrivilege> result)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql))) {
            if (parameter != null) {
                ps.setString(1, parameter);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(new org.eclipse.daanse.sql.jdbc.record.schema.ObjectPrivilegeRecord(
                            rs.getString("object_kind"), Optional.empty(), Optional.ofNullable(schemaName),
                            rs.getString("object_name"), Optional.ofNullable(rs.getString("grantor")),
                            rs.getString("grantee"), rs.getString("privilege_type"),
                            Optional.of(rs.getBoolean("is_grantable") ? "YES" : "NO"),
                            rs.getString("specific_name")));
                }
            }
        }
    }


    @Override
    public Optional<List<ColumnPrivilege>> getColumnPrivileges(Connection connection, String catalog, String schema,
            String tableName, String columnNamePattern) throws SQLException {
        // The access control list of each column: the grants on the column itself, not those on
        // its table, which information_schema.column_privileges repeats for every column.
        StringBuilder sql = new StringBuilder("""
                SELECT att.attname AS column_name, pg_get_userbyid(a.grantor) AS grantor,
                        CASE WHEN a.grantee = 0 THEN 'PUBLIC' ELSE pg_get_userbyid(a.grantee) END AS grantee,
                        a.privilege_type, CASE WHEN a.is_grantable THEN 'YES' ELSE 'NO' END AS is_grantable
                FROM pg_attribute att
                JOIN pg_class c ON c.oid = att.attrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace, aclexplode(att.attacl) a
                WHERE n.nspname = ? AND c.relname = ? AND att.attnum > 0 AND NOT att.attisdropped
                    AND {VISIBLE_RELATION c n} AND {CONCERNS_USER a}
                """);
        boolean hasColumnFilter = columnNamePattern != null && !columnNamePattern.isBlank()
                && !"%".equals(columnNamePattern);
        if (hasColumnFilter) {
            sql.append("  AND att.attname LIKE ?\n");
        }
        sql.append("ORDER BY column_name, privilege_type, grantee");

        String schemaName = resolveSchema(schema, connection);
        List<ColumnPrivilege> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql.toString()))) {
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
                    String privilege = rs.getString("privilege_type");
                    String isGrantable = rs.getString("is_grantable");

                    ColumnReference colRef = new ColumnReference(Optional.of(tableRef), columnName);
                    result.add(new ColumnPrivilegeRecord(colRef, Optional.ofNullable(grantor), grantee, privilege,
                            Optional.ofNullable(isGrantable)));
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
        // pg_auth_members: every membership edge incl. grantor and ADMIN OPTION; in USER those of
        // the user and of the roles it has, as information_schema.applicable_roles has them.
        String sql = """
                SELECT m.rolname AS grantee, r.rolname AS role_name,
                        g.rolname AS grantor, am.admin_option
                FROM pg_auth_members am
                JOIN pg_roles r ON r.oid = am.roleid
                JOIN pg_roles m ON m.oid = am.member
                LEFT JOIN pg_roles g ON g.oid = am.grantor
                WHERE {HELD_ROLE am.member}
                ORDER BY grantee, role_name
                """;
        List<org.eclipse.daanse.sql.jdbc.api.schema.RoleMembership> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql));
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                result.add(new org.eclipse.daanse.sql.jdbc.record.schema.RoleMembershipRecord(
                        rs.getString("grantee"), rs.getString("role_name"),
                        Optional.ofNullable(rs.getString("grantor")),
                        Optional.of(rs.getBoolean("admin_option") ? "YES" : "NO")));
            }
        }
        return Optional.of(List.copyOf(result));
    }

    @Override
    public Optional<List<org.eclipse.daanse.sql.jdbc.api.schema.DatabasePrincipal>> getAllPrincipals(Connection connection)
            throws SQLException {
        // pg_roles is world-readable; rolcanlogin separates users from roles. In USER the user and
        // the roles it has.
        String sql = "SELECT rolname, rolcanlogin FROM pg_roles r WHERE {HELD_ROLE r.oid} ORDER BY rolname";
        List<org.eclipse.daanse.sql.jdbc.api.schema.DatabasePrincipal> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(scoped(sql));
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                result.add(new org.eclipse.daanse.sql.jdbc.record.schema.DatabasePrincipalRecord(rs.getString("rolname"),
                        rs.getBoolean("rolcanlogin") ? org.eclipse.daanse.sql.jdbc.api.schema.DatabasePrincipal.KIND_USER
                                : org.eclipse.daanse.sql.jdbc.api.schema.DatabasePrincipal.KIND_ROLE));
            }
        }
        return Optional.of(List.copyOf(result));
    }
}

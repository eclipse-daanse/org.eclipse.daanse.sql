/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.daanse.sql.dialect.db.common.metadata;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.JDBCType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

import org.eclipse.daanse.sql.jdbc.api.JdbcTypeCodes;
import org.eclipse.daanse.sql.jdbc.api.MetadataProvider;
import org.eclipse.daanse.sql.jdbc.api.schema.TableDefinition;
import org.eclipse.daanse.sql.jdbc.record.schema.ColumnDefinitionRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ColumnMetaDataRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.TableDefinitionRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.TableMetaDataRecord;
import org.eclipse.daanse.sql.model.schema.CatalogReference;
import org.eclipse.daanse.sql.model.schema.ColumnDefinition;
import org.eclipse.daanse.sql.model.schema.ColumnMetaData;
import org.eclipse.daanse.sql.model.schema.ColumnReference;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.model.schema.TableReference;

/**
 * Tables and columns as the JDBC driver reports them, with the comments a driver leaves out taken
 * from the provider's own reading. For a database whose driver gives no {@code REMARKS}: the
 * provider reads the comments in bulk, and the tables and columns keep the types and sizes the
 * driver reports. A row is named as the snapshot names a driver's row, the schema in its catalog.
 */
public final class DriverMetadata {

    /** The comments a provider read, by schema, table or view, and column. */
    @FunctionalInterface
    public interface Comments {

        /**
         * {@return the comment, or {@code null} for none}
         *
         * @param schema the schema of the table or view
         * @param table  the table or view
         * @param column the column, or {@code null} for the table's or view's own comment
         */
        String of(String schema, String table, String column);
    }

    /** The default of a column as the provider reads it, from the one the driver reports. */
    @FunctionalInterface
    public interface Defaults {

        /**
         * {@return the default as text, or {@code null} for none}
         *
         * @param namespace     the column's schema, or for a driver without schemas its catalog
         * @param table         the column's table
         * @param column        the column
         * @param driverDefault the default the driver reports, or {@code null}
         */
        String of(String namespace, String table, String column, String driverDefault);
    }

    private DriverMetadata() {
    }

    /**
     * {@link java.sql.DatabaseMetaData#getTables}, each table and view with the driver's remarks or
     * else its comment from {@code comments}.
     *
     * @param connection       the connection to read through
     * @param catalog          as for {@code getTables}
     * @param schemaPattern    as for {@code getTables}
     * @param tableNamePattern as for {@code getTables}
     * @param types            as for {@code getTables}
     * @param comments         the comments the driver leaves out
     * @return the tables and views
     * @throws SQLException when the driver fails
     */
    public static List<TableDefinition> tables(Connection connection, String catalog, String schemaPattern,
            String tableNamePattern, String[] types, Comments comments) throws SQLException {
        List<TableDefinition> tables = new ArrayList<>();
        try (ResultSet rs = connection.getMetaData().getTables(catalog, schemaPattern, tableNamePattern, types)) {
            while (rs.next()) {
                String catalogName = rs.getString("TABLE_CAT");
                String schemaName = rs.getString("TABLE_SCHEM");
                String tableName = rs.getString("TABLE_NAME");
                String tableType = rs.getString("TABLE_TYPE");
                Optional<String> remarks = Optional.ofNullable(rs.getString("REMARKS"))
                        .or(() -> Optional.ofNullable(comments.of(schemaName, tableName, null)));
                TableReference table = new TableReference(namespace(catalogName, schemaName), tableName, tableType);
                tables.add(new TableDefinitionRecord(table, new TableMetaDataRecord(remarks, Optional.empty(),
                        Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty())));
            }
        }
        return List.copyOf(tables);
    }

    /**
     * {@link java.sql.DatabaseMetaData#getColumns}, read left to right, each column with the
     * driver's remarks or else its comment from {@code comments}, its type code read as
     * {@link JdbcTypeCodes} reads it with {@code provider}, the provider that reads through the driver.
     *
     * @param connection        the connection to read through
     * @param provider          the provider of the type codes
     * @param catalog           as for {@code getColumns}
     * @param schemaPattern     as for {@code getColumns}
     * @param tableNamePattern  as for {@code getColumns}
     * @param columnNamePattern as for {@code getColumns}
     * @param comments          the comments the driver leaves out
     * @return the columns
     * @throws SQLException when the driver fails
     */
    public static List<ColumnDefinition> columns(Connection connection, MetadataProvider provider, String catalog,
            String schemaPattern, String tableNamePattern, String columnNamePattern, Comments comments)
            throws SQLException {
        return columns(connection, provider, catalog, schemaPattern, tableNamePattern, columnNamePattern, comments,
                (namespace, table, column, driverDefault) -> driverDefault);
    }

    /**
     * {@link java.sql.DatabaseMetaData#getColumns}, as
     * {@link #columns(Connection, MetadataProvider, String, String, String, String, Comments)}, each
     * column with the default {@code defaults} makes of the driver's.
     *
     * @param connection        the connection to read through
     * @param provider          the provider of the type codes
     * @param catalog           as for {@code getColumns}
     * @param schemaPattern     as for {@code getColumns}
     * @param tableNamePattern  as for {@code getColumns}
     * @param columnNamePattern as for {@code getColumns}
     * @param comments          the comments the driver leaves out
     * @param defaults          the defaults as the provider reads them
     * @return the columns
     * @throws SQLException when the driver fails
     */
    public static List<ColumnDefinition> columns(Connection connection, MetadataProvider provider, String catalog,
            String schemaPattern, String tableNamePattern, String columnNamePattern, Comments comments,
            Defaults defaults) throws SQLException {
        List<ColumnDefinition> columns = new ArrayList<>();
        DatabaseMetaData metaData = connection.getMetaData();
        JdbcTypeCodes codes = JdbcTypeCodes.forDatabase(provider, metaData);
        try (ResultSet rs = metaData.getColumns(catalog, schemaPattern, tableNamePattern, columnNamePattern)) {
            while (rs.next()) {
                String catalogName = rs.getString("TABLE_CAT");
                String schemaName = rs.getString("TABLE_SCHEM");
                String tableName = rs.getString("TABLE_NAME");
                String columnName = rs.getString("COLUMN_NAME");
                int dataType = rs.getInt("DATA_TYPE");
                String typeName = rs.getString("TYPE_NAME");
                OptionalInt columnSize = optionalInt(rs, "COLUMN_SIZE");
                OptionalInt decimalDigits = optionalInt(rs, "DECIMAL_DIGITS");
                OptionalInt numPrecRadix = optionalInt(rs, "NUM_PREC_RADIX");
                OptionalInt nullable = optionalInt(rs, "NULLABLE");
                Optional<String> remarks = Optional.ofNullable(rs.getString("REMARKS"))
                        .or(() -> Optional.ofNullable(comments.of(schemaName, tableName, columnName)));
                String namespace = schemaName != null ? schemaName : catalogName;
                Optional<String> columnDefault = Optional.ofNullable(
                        defaults.of(namespace, tableName, columnName, rs.getString("COLUMN_DEF")));
                OptionalInt charOctetLength = optionalInt(rs, "CHAR_OCTET_LENGTH");
                ColumnMetaData.AutoIncrement autoIncrement = ColumnMetaData.AutoIncrement
                        .ofString(rs.getString("IS_AUTOINCREMENT"));
                ColumnMetaData.GeneratedColumn generatedColumn = ColumnMetaData.GeneratedColumn
                        .ofString(rs.getString("IS_GENERATEDCOLUMN"));

                JDBCType jdbcType = codes.jdbcType(dataType, typeName, tableName, columnName);
                ColumnMetaData.Nullability nullability = nullable.isPresent()
                        ? ColumnMetaData.Nullability.of(nullable.getAsInt())
                        : ColumnMetaData.Nullability.UNKNOWN;
                TableReference table = new TableReference(namespace(catalogName, schemaName), tableName);
                columns.add(new ColumnDefinitionRecord(new ColumnReference(Optional.of(table), columnName),
                        new ColumnMetaDataRecord(jdbcType, typeName, columnSize, decimalDigits, numPrecRadix,
                                nullability, charOctetLength, remarks, columnDefault, autoIncrement,
                                generatedColumn)));
            }
        }
        return List.copyOf(columns);
    }

    /** The schema in its catalog; for a driver without schemas, the catalog as the schema. */
    private static Optional<SchemaReference> namespace(String catalogName, String schemaName) {
        Optional<CatalogReference> catalog = Optional.ofNullable(catalogName).map(CatalogReference::new);
        if (schemaName != null) {
            return Optional.of(new SchemaReference(catalog, schemaName));
        }
        return Optional.ofNullable(catalogName).map(name -> new SchemaReference(Optional.empty(), name));
    }

    private static OptionalInt optionalInt(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? OptionalInt.empty() : OptionalInt.of(value);
    }
}

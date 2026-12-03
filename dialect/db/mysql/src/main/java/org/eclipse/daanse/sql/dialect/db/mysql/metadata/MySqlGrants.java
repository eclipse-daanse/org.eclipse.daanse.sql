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
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import org.eclipse.daanse.sql.jdbc.api.MetadataScope;
import org.eclipse.daanse.sql.jdbc.api.schema.ColumnPrivilege;
import org.eclipse.daanse.sql.jdbc.api.schema.ObjectPrivilege;
import org.eclipse.daanse.sql.jdbc.api.schema.RoleMembership;
import org.eclipse.daanse.sql.jdbc.api.schema.TablePrivilege;
import org.eclipse.daanse.sql.jdbc.record.schema.ColumnPrivilegeRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.ObjectPrivilegeRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.RoleMembershipRecord;
import org.eclipse.daanse.sql.jdbc.record.schema.TablePrivilegeRecord;
import org.eclipse.daanse.sql.model.schema.ColumnReference;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.model.schema.TableReference;

/**
 * The grants on tables, columns and routines of MySQL and MariaDB, which keep them alike: every
 * grant in the grant tables of the schema {@code mysql}, which only a reader with a right on them
 * may read; the grants of the user itself in {@code information_schema} and in
 * {@code SHOW GRANTS}, which every user may read. A grantee and a grantor are named by the user or
 * role alone, without the host, as the principals are. And whether a session holds the rights with
 * which it sees the whole database, which both read from {@code SHOW GRANTS} alike, and the roles
 * granted to the user, which both show in {@code information_schema.APPLICABLE_ROLES}.
 */
public final class MySqlGrants {

    private MySqlGrants() {
    }

    /**
     * {@link MetadataScope#DATABASE} where the connection holds {@code privileges} on every object
     * and may read each of {@code tables} of the schema {@code mysql}, each tried once; otherwise
     * {@link MetadataScope#USER}. The privileges are those {@code SHOW GRANTS} shows for the session:
     * of the account and of the roles active in it.
     *
     * @param connection the session
     * @param privileges the privileges, in capitals, as {@code SHOW GRANTS} names them
     * @param tables     the grant tables, without the schema {@code mysql}
     * @return the scope; {@link MetadataScope#USER} also where a statement fails
     */
    public static MetadataScope effectiveScope(Connection connection, List<String> privileges, List<String> tables) {
        try (Statement statement = connection.createStatement()) {
            List<String> lines = new ArrayList<>();
            try (ResultSet rs = statement.executeQuery("SHOW GRANTS")) {
                while (rs.next()) {
                    lines.add(rs.getString(1));
                }
            }
            if (!holdsOnEveryObject(lines, privileges)) {
                return MetadataScope.USER;
            }
            for (String table : tables) {
                try (ResultSet rs = statement.executeQuery("SELECT 1 FROM mysql." + table + " LIMIT 0")) {
                    rs.next();
                }
            }
            return MetadataScope.DATABASE;
        } catch (SQLException e) {
            return MetadataScope.USER;
        }
    }

    /**
     * {@return {@code privileges} on every object, as a {@code GRANT} names them:
     * {@code SELECT, SHOW VIEW ON *.*}}
     *
     * @param privileges the privileges, in capitals
     */
    public static String onEveryObject(List<String> privileges) {
        return String.join(", ", privileges) + " ON *.*";
    }

    /**
     * Whether the lines of {@code SHOW GRANTS} grant each of {@code privileges} on every object
     * ({@code ON *.*}), one by one or as {@code ALL PRIVILEGES}, and revoke none of them anywhere.
     * MySQL shows a privilege granted on every object and revoked on a schema, where
     * {@code partial_revokes} is on, as a line of its own: a reader holding it so does not see that
     * schema whole.
     */
    static boolean holdsOnEveryObject(List<String> lines, List<String> privileges) {
        Set<String> granted = new HashSet<>();
        for (String line : lines) {
            Set<String> revoked = GrantLine.revoked(line);
            if (revoked.contains("ALL") || !Collections.disjoint(revoked, privileges)) {
                return false;
            }
            granted.addAll(GrantLine.onEveryObject(line));
        }
        return granted.contains("ALL") || granted.containsAll(privileges);
    }

    /**
     * {@return every grant on a table of {@code schema}, from {@code mysql.tables_priv}}
     *
     * @param connection       the connection to read through
     * @param schema           the schema
     * @param tableNamePattern a {@code LIKE} pattern; every table for {@code null}
     * @throws SQLException when the query fails
     */
    public static List<TablePrivilege> tablesPriv(Connection connection, String schema, String tableNamePattern)
            throws SQLException {
        String sql = """
                SELECT Table_name, User, Grantor, Table_priv
                FROM mysql.tables_priv
                WHERE Db = ? AND Table_priv <> '' AND Table_name LIKE ?
                ORDER BY Table_name, User
                """;
        List<TablePrivilege> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schema);
            ps.setString(2, pattern(tableNamePattern));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<String> privileges = privileges(rs.getString("Table_priv"));
                    boolean grantable = privileges.remove("GRANT");
                    for (String privilege : privileges) {
                        result.add(new TablePrivilegeRecord(table(schema, rs.getString("Table_name")),
                                account(rs.getString("Grantor")), rs.getString("User"), privilege,
                                grantable(grantable)));
                    }
                }
            }
        }
        return List.copyOf(result);
    }

    /**
     * Every grant on a column of a table, from {@code mysql.columns_priv}; whether it may be granted
     * on and by whom it was granted, from the row of the table in {@code mysql.tables_priv}.
     *
     * @param connection        the connection to read through
     * @param schema            the schema of the table
     * @param tableName         the table
     * @param columnNamePattern a {@code LIKE} pattern; every column for {@code null}
     * @return the grants
     * @throws SQLException when the query fails
     */
    public static List<ColumnPrivilege> columnsPriv(Connection connection, String schema, String tableName,
            String columnNamePattern) throws SQLException {
        String sql = """
                SELECT c.Column_name, c.User, t.Grantor, c.Column_priv,
                        CASE WHEN FIND_IN_SET('Grant', t.Table_priv) > 0 THEN 'YES' ELSE 'NO' END AS grantable
                FROM mysql.columns_priv c
                LEFT JOIN mysql.tables_priv t ON t.Host = c.Host AND t.Db = c.Db AND t.User = c.User
                        AND t.Table_name = c.Table_name
                WHERE c.Db = ? AND c.Table_name = ? AND c.Column_name LIKE ?
                ORDER BY c.Column_name, c.User
                """;
        List<ColumnPrivilege> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schema);
            ps.setString(2, tableName);
            ps.setString(3, pattern(columnNamePattern));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    for (String privilege : privileges(rs.getString("Column_priv"))) {
                        result.add(new ColumnPrivilegeRecord(column(schema, tableName, rs.getString("Column_name")),
                                account(rs.getString("Grantor")), rs.getString("User"), privilege,
                                Optional.of(rs.getString("grantable"))));
                    }
                }
            }
        }
        return List.copyOf(result);
    }

    /**
     * {@return every grant on a routine of {@code schema}, from {@code mysql.procs_priv}}
     *
     * @param connection the connection to read through
     * @param schema     the schema
     * @throws SQLException when the query fails
     */
    public static List<ObjectPrivilege> procsPriv(Connection connection, String schema) throws SQLException {
        String sql = """
                SELECT Routine_name, Routine_type, User, Grantor, Proc_priv
                FROM mysql.procs_priv
                WHERE Db = ?
                ORDER BY Routine_name, User
                """;
        List<ObjectPrivilege> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schema);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<String> privileges = privileges(rs.getString("Proc_priv"));
                    boolean grantable = privileges.remove("GRANT");
                    for (String privilege : privileges) {
                        result.add(new ObjectPrivilegeRecord(rs.getString("Routine_type"), Optional.empty(),
                                Optional.of(schema), rs.getString("Routine_name"), account(rs.getString("Grantor")),
                                rs.getString("User"), privilege, grantable(grantable)));
                    }
                }
            }
        }
        return List.copyOf(result);
    }

    /**
     * The grants on the tables of {@code schema} that {@code information_schema.TABLE_PRIVILEGES}
     * shows the user: those to the user itself, not those to its roles.
     *
     * @param connection       the connection of the user
     * @param schema           the schema
     * @param tableNamePattern a {@code LIKE} pattern; every table for {@code null}
     * @return the grants, without their grantor
     * @throws SQLException when the query fails
     */
    public static List<TablePrivilege> ownTablePrivileges(Connection connection, String schema, String tableNamePattern)
            throws SQLException {
        String sql = """
                SELECT TABLE_NAME, GRANTEE, PRIVILEGE_TYPE, IS_GRANTABLE
                FROM information_schema.TABLE_PRIVILEGES
                WHERE TABLE_SCHEMA = ? AND TABLE_NAME LIKE ?
                ORDER BY TABLE_NAME, GRANTEE
                """;
        List<TablePrivilege> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schema);
            ps.setString(2, pattern(tableNamePattern));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(new TablePrivilegeRecord(table(schema, rs.getString("TABLE_NAME")), Optional.empty(),
                            account(rs.getString("GRANTEE")).orElseThrow(), rs.getString("PRIVILEGE_TYPE"),
                            Optional.of(rs.getString("IS_GRANTABLE"))));
                }
            }
        }
        return List.copyOf(result);
    }

    /**
     * The grants on the columns of a table that {@code information_schema.COLUMN_PRIVILEGES} shows
     * the user: those to the user itself.
     *
     * @param connection        the connection of the user
     * @param schema            the schema of the table
     * @param tableName         the table
     * @param columnNamePattern a {@code LIKE} pattern; every column for {@code null}
     * @return the grants, without their grantor
     * @throws SQLException when the query fails
     */
    public static List<ColumnPrivilege> ownColumnPrivileges(Connection connection, String schema, String tableName,
            String columnNamePattern) throws SQLException {
        String sql = """
                SELECT COLUMN_NAME, GRANTEE, PRIVILEGE_TYPE, IS_GRANTABLE
                FROM information_schema.COLUMN_PRIVILEGES
                WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND COLUMN_NAME LIKE ?
                ORDER BY COLUMN_NAME, GRANTEE
                """;
        List<ColumnPrivilege> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, schema);
            ps.setString(2, tableName);
            ps.setString(3, pattern(columnNamePattern));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(new ColumnPrivilegeRecord(column(schema, tableName, rs.getString("COLUMN_NAME")),
                            Optional.empty(), account(rs.getString("GRANTEE")).orElseThrow(),
                            rs.getString("PRIVILEGE_TYPE"), Optional.of(rs.getString("IS_GRANTABLE"))));
                }
            }
        }
        return List.copyOf(result);
    }

    /**
     * {@return the account of the connection, as {@code SHOW GRANTS FOR} names it:
     * {@code `user`@`host`}}
     *
     * @param connection the connection
     * @throws SQLException when the query fails
     */
    public static String currentAccount(Connection connection) throws SQLException {
        String account = currentUserAtHost(connection);
        int at = account.lastIndexOf('@');
        return at < 0 ? quote(account) : quote(account.substring(0, at)) + "@" + quote(account.substring(at + 1));
    }

    /**
     * {@return the name of the user of the connection, without the host}
     *
     * @param connection the connection
     * @throws SQLException when the query fails
     */
    public static String currentUser(Connection connection) throws SQLException {
        return account(currentUserAtHost(connection)).orElseThrow();
    }

    /** The account of the connection as the server names it: {@code user@host}, unquoted. */
    private static String currentUserAtHost(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SELECT CURRENT_USER()")) {
            rs.next();
            return rs.getString(1);
        }
    }

    /**
     * The roles granted to the user and to its roles, from {@code information_schema.APPLICABLE_ROLES},
     * each grantee named without its host as the principals are; MySQL from 8.0 and MariaDB keep it.
     *
     * @param connection the connection of the user
     * @return the memberships, without their grantor
     * @throws SQLException when the query fails, as on MySQL before 8.0
     */
    public static List<RoleMembership> applicableRoles(Connection connection) throws SQLException {
        String sql = """
                SELECT GRANTEE, ROLE_NAME, IS_GRANTABLE FROM information_schema.APPLICABLE_ROLES
                ORDER BY GRANTEE, ROLE_NAME
                """;
        List<RoleMembership> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                result.add(new RoleMembershipRecord(account(rs.getString("GRANTEE")).orElseThrow(),
                        rs.getString("ROLE_NAME"), Optional.empty(), Optional.of(rs.getString("IS_GRANTABLE"))));
            }
        }
        return List.copyOf(result);
    }

    /**
     * The grants on single tables and routines of {@code SHOW GRANTS FOR grantee}, {@code grantee}
     * quoted as {@link #currentAccount} or {@link #quote} quote it.
     *
     * @param connection the connection to read through
     * @param grantee    the quoted account or role
     * @return the grants, in the order of the lines
     * @throws SQLException when the query fails
     */
    public static List<GrantLine.Grant> showGrants(Connection connection, String grantee) throws SQLException {
        List<GrantLine.Grant> grants = new ArrayList<>();
        try (Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SHOW GRANTS FOR " + grantee)) {
            while (rs.next()) {
                GrantLine.parse(rs.getString(1)).ifPresent(grants::add);
            }
        }
        return grants;
    }

    /**
     * {@return the grants of {@code grants} on whole tables of {@code schema}, without their
     * grantor}
     *
     * @param grants           as {@link #showGrants} reads them
     * @param schema           the schema
     * @param tableNamePattern a {@code LIKE} pattern; every table for {@code null}
     */
    public static List<TablePrivilege> tablePrivileges(List<GrantLine.Grant> grants, String schema,
            String tableNamePattern) {
        List<TablePrivilege> result = new ArrayList<>();
        for (GrantLine.Grant grant : grants) {
            if (grant.kind() == GrantLine.Kind.TABLE && grant.schema().equals(schema)
                    && like(grant.object(), tableNamePattern)) {
                for (GrantLine.Privilege privilege : grant.privileges()) {
                    if (privilege.columns().isEmpty()) {
                        result.add(new TablePrivilegeRecord(table(schema, grant.object()), Optional.empty(),
                                grant.grantee(), privilege.name(), grantable(grant.grantable())));
                    }
                }
            }
        }
        return result;
    }

    /**
     * {@return the grants of {@code grants} on columns of a table, without their grantor}
     *
     * @param grants            as {@link #showGrants} reads them
     * @param schema            the schema of the table
     * @param tableName         the table
     * @param columnNamePattern a {@code LIKE} pattern; every column for {@code null}
     */
    public static List<ColumnPrivilege> columnPrivileges(List<GrantLine.Grant> grants, String schema, String tableName,
            String columnNamePattern) {
        List<ColumnPrivilege> result = new ArrayList<>();
        for (GrantLine.Grant grant : grants) {
            if (grant.kind() == GrantLine.Kind.TABLE && grant.schema().equals(schema)
                    && grant.object().equals(tableName)) {
                for (GrantLine.Privilege privilege : grant.privileges()) {
                    for (String columnName : privilege.columns()) {
                        if (like(columnName, columnNamePattern)) {
                            result.add(new ColumnPrivilegeRecord(column(schema, tableName, columnName),
                                    Optional.empty(), grant.grantee(), privilege.name(),
                                    grantable(grant.grantable())));
                        }
                    }
                }
            }
        }
        return result;
    }

    /**
     * {@return the grants of {@code grants} on routines of {@code schema}, without their grantor}
     *
     * @param grants as {@link #showGrants} reads them
     * @param schema the schema
     */
    public static List<ObjectPrivilege> routinePrivileges(List<GrantLine.Grant> grants, String schema) {
        List<ObjectPrivilege> result = new ArrayList<>();
        for (GrantLine.Grant grant : grants) {
            if (grant.kind() != GrantLine.Kind.TABLE && grant.schema().equals(schema)) {
                for (GrantLine.Privilege privilege : grant.privileges()) {
                    result.add(new ObjectPrivilegeRecord(grant.kind().name(), Optional.empty(), Optional.of(schema),
                            grant.object(), Optional.empty(), grant.grantee(), privilege.name(),
                            grantable(grant.grantable())));
                }
            }
        }
        return result;
    }

    /**
     * The user or role an account names, without its host: {@code 'clerk'@'%'}, {@code clerk@%} and
     * {@code clerk} are {@code clerk}. Empty for none or an empty one.
     */
    static Optional<String> account(String account) {
        if (account == null || account.isEmpty()) {
            return Optional.empty();
        }
        if (account.startsWith("'")) {
            int end = account.indexOf("'@'");
            String user = end < 0 ? account.substring(1, account.length() - 1) : account.substring(1, end);
            return Optional.of(user.replace("''", "'"));
        }
        int at = account.lastIndexOf('@');
        return Optional.of(at < 0 ? account : account.substring(0, at));
    }

    /**
     * {@return {@code name} as a quoted identifier, a backquote in it doubled}
     *
     * @param name the name
     */
    public static String quote(String name) {
        return "`" + name.replace("`", "``") + "`";
    }

    /** The privileges of a set as the grant tables keep it, {@code Select,Alter Routine}, in capitals. */
    static List<String> privileges(String set) {
        List<String> privileges = new ArrayList<>();
        if (set != null) {
            for (String privilege : set.split(",")) {
                if (!privilege.isBlank()) {
                    privileges.add(privilege.strip().toUpperCase(Locale.ROOT));
                }
            }
        }
        return privileges;
    }

    /** Whether a grant may be granted on, as {@code information_schema} says it: {@code YES} or {@code NO}. */
    private static Optional<String> grantable(boolean grantable) {
        return Optional.of(grantable ? "YES" : "NO");
    }

    private static String pattern(String pattern) {
        return pattern == null || pattern.isBlank() ? "%" : pattern;
    }

    /** Whether {@code value} matches the {@code LIKE} pattern {@code pattern}; every value for none. */
    private static boolean like(String value, String pattern) {
        if (pattern == null || pattern.isBlank() || "%".equals(pattern)) {
            return true;
        }
        StringBuilder regex = new StringBuilder();
        for (char c : pattern.toCharArray()) {
            regex.append(switch (c) {
            case '%' -> ".*";
            case '_' -> ".";
            default -> Pattern.quote(String.valueOf(c));
            });
        }
        return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE).matcher(value).matches();
    }

    private static TableReference table(String schema, String table) {
        return new TableReference(Optional.of(new SchemaReference(Optional.empty(), schema)), table);
    }

    private static ColumnReference column(String schema, String table, String column) {
        return new ColumnReference(Optional.of(table(schema, table)), column);
    }
}

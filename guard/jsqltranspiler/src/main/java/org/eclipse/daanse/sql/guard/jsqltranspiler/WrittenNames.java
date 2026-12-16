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
 *   SmartCity Jena, Stefan Bischof - initial
 */
package org.eclipse.daanse.sql.guard.jsqltranspiler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.eclipse.daanse.sql.dialect.api.Dialect;
import org.eclipse.daanse.sql.dialect.api.IdentifierQuotingPolicy;

import net.sf.jsqlparser.expression.Alias;
import net.sf.jsqlparser.expression.AnalyticExpression;
import net.sf.jsqlparser.expression.WindowDefinition;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.PlainSelect;

/**
 * The names a statement defines for itself, written so that every database reads each of
 * them as one name: aliases of tables, sub queries, common table expressions and output
 * columns, the qualifiers that refer to them, and the columns of {@code JOIN ... USING}.
 * Named windows are written into the window functions that use them.
 */
final class WrittenNames {

    private static final Pattern PLAIN_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*");

    private WrittenNames() {
    }

    /**
     * Writes each {@code OVER w} with the definition of the window {@code w} and drops the
     * {@code WINDOW} clause, so that the window's expressions are written, and checked, where
     * they are used. A window defined from another window is refused.
     */
    static void inlineWindows(Statement statement) {
        AstWalk.walk(statement, node -> {
            if (node instanceof PlainSelect select && select.getWindowDefinitions() != null
                    && !select.getWindowDefinitions().isEmpty()) {
                Map<String, WindowDefinition> windows = new HashMap<>();
                for (WindowDefinition window : select.getWindowDefinitions()) {
                    if (window.getBaseWindowName() != null) {
                        throw new StatementPolicy.RefusedException("A window may not be defined from another window.");
                    }
                    windows.put(CanonicalNames.lower(window.getWindowName()), window);
                }
                AstWalk.walk(select, inner -> {
                    if (inner instanceof AnalyticExpression analytic && analytic.getWindowName() != null) {
                        WindowDefinition window = windows.get(CanonicalNames.lower(analytic.getWindowName()));
                        if (window == null) {
                            throw new StatementPolicy.RefusedException(
                                    "Window " + analytic.getWindowName() + " is not defined.");
                        }
                        WindowDefinition inline = new WindowDefinition();
                        inline.setPartitionExpressionList(window.getPartitionExpressionList());
                        inline.setOrderByElements(window.getOrderByElements());
                        inline.setWindowElement(window.getWindowElement());
                        analytic.setWindowName(null);
                        analytic.setWindowDefinition(inline);
                    }
                });
                select.setWindowDefinitions(null);
            }
        });
    }

    /** Writes the statement's own names as described above, before it is deparsed. */
    static void normalize(Statement statement, Dialect dialect) {
        Set<String> aliases = new HashSet<>();
        AstWalk.walk(statement, node -> {
            if (node instanceof Alias alias && alias.getName() != null) {
                aliases.add(alias.getName());
            }
        });
        AstWalk.walk(statement, node -> {
            if (node instanceof Alias alias && alias.getName() != null) {
                alias.setName(aliasName(alias.getName(), dialect));
                if (alias.getAliasColumns() != null) {
                    List<Alias.AliasColumn> columns = alias.getAliasColumns().stream()
                            .map(c -> new Alias.AliasColumn(aliasName(c.name, dialect), c.colDataType)).toList();
                    alias.setAliasColumns(new ArrayList<>(columns));
                }
            } else if (node instanceof Join join && join.getUsingColumns() != null) {
                for (Column column : join.getUsingColumns()) {
                    column.setColumnName(
                            dialect.quoteIdentifierWith(unquoted(column.getColumnName()), IdentifierQuotingPolicy.ALWAYS));
                }
            }
        });
        // the qualifier of a column names its alias as the declaration does
        for (Object qualified : columnsQualifiedByAName(statement)) {
            Column column = (Column) qualified;
            String name = column.getTable().getName();
            if (aliases.contains(name)) {
                column.getTable().setName(aliasName(name, dialect));
            } else {
                column.getTable().setName(quoted(name, dialect));
            }
        }
        // every column name quoted already: the deparser writes a quoted name as it is, and a
        // part it prints as the parser does (KEEP, a window frame) then names it quoted too
        AstWalk.walk(statement, node -> {
            if (node instanceof Column column && column.getColumnName() != null) {
                column.setColumnName(quoted(column.getColumnName(), dialect));
                if (column.getTable() != null && column.getTable().getSchemaName() != null) {
                    column.getTable().setSchemaName(quoted(column.getTable().getSchemaName(), dialect));
                }
            }
        });
    }

    /** A name quoted by the dialect, once: a name the dialect has quoted already stays as it is. */
    private static String quoted(String name, Dialect dialect) {
        return dialect.quoteIdentifierWith(unquoted(name), IdentifierQuotingPolicy.ALWAYS);
    }

    private static List<Object> columnsQualifiedByAName(Statement statement) {
        List<Object> columns = new ArrayList<>();
        AstWalk.walk(statement, node -> {
            if (node instanceof Column column && column.getTable() != null && column.getTable().getName() != null
                    && column.getTable().getSchemaName() == null) {
                columns.add(column);
            }
        });
        return columns;
    }

    /**
     * An alias as it is written: a plain identifier as the query wrote it, so that it keeps
     * its case folding; anything else read without its quotes and quoted by the dialect.
     */
    static String aliasName(String name, Dialect dialect) {
        if (name == null || PLAIN_IDENTIFIER.matcher(name).matches()) {
            return name;
        }
        return dialect.quoteIdentifierWith(unquoted(name), IdentifierQuotingPolicy.ALWAYS);
    }

    /** A name as written without its quotes: {@code "a""b"} is {@code a"b}. */
    static String unquoted(String name) {
        if (name == null || name.length() < 2) {
            return name;
        }
        char first = name.charAt(0);
        char last = name.charAt(name.length() - 1);
        if (first == '"' && last == '"') {
            return name.substring(1, name.length() - 1).replace("\"\"", "\"");
        }
        if (first == '`' && last == '`') {
            return name.substring(1, name.length() - 1).replace("``", "`");
        }
        if (first == '[' && last == ']') {
            return name.substring(1, name.length() - 1).replace("]]", "]");
        }
        return name;
    }
}

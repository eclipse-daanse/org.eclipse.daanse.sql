/*
 * Copyright (c) 2025 Contributors to the Eclipse Foundation.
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
package org.eclipse.daanse.sql.deparser.jsqlparser;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.daanse.sql.dialect.api.Dialect;
import org.eclipse.daanse.sql.dialect.api.IdentifierQuotingPolicy;

import net.sf.jsqlparser.expression.CollateExpression;
import net.sf.jsqlparser.expression.DateValue;
import net.sf.jsqlparser.expression.DoubleValue;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.JsonExpression;
import net.sf.jsqlparser.expression.KeepExpression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.OracleHierarchicalExpression;
import net.sf.jsqlparser.expression.operators.relational.FullTextSearch;
import net.sf.jsqlparser.expression.operators.relational.IsDistinctExpression;
import net.sf.jsqlparser.expression.operators.relational.JsonOperator;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.TimeValue;
import net.sf.jsqlparser.expression.TimestampValue;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.SelectVisitor;
import net.sf.jsqlparser.util.deparser.ExpressionDeParser;

public class BasicDialectExpressionDeParser extends ExpressionDeParser {

    private final Dialect dialect;
    private final Deque<Set<String>> aliasScopes = new ArrayDeque<>();

    public BasicDialectExpressionDeParser(Dialect dialect) {
        super();
        this.builder = new StringBuilder();
        this.dialect = dialect;
    }

    public BasicDialectExpressionDeParser(SelectVisitor<StringBuilder> selectVisitor, StringBuilder buffer,
            Dialect dialect) {
        super(selectVisitor, buffer);
        this.dialect = dialect;
    }

    // Alias scope management — populated by BasicDialectSelectDeParser per PlainSelect.

    void pushAliasScope(Set<String> aliases) {
        aliasScopes.push(aliases);
    }

    void popAliasScope() {
        aliasScopes.pop();
    }

    private boolean isDeclaredAlias(String name) {
        for (Set<String> scope : aliasScopes) {
            if (scope.contains(name)) {
                return true;
            }
        }
        return false;
    }

    // Identifier Quoting

    @Override
    public <S> StringBuilder visit(Column tableColumn, S context) {
        final Table table = tableColumn.getTable();

        if (table != null) {
            String name = table.getName();
            if (name != null && !name.isEmpty()) {
                if (isDeclaredAlias(name)) {
                    // Alias declared in an enclosing FROM scope — written as its declaration
                    // is, so that it matches it (an unquoted alias keeps its case folding).
                    builder.append(aliasName(name, dialect)).append('.');
                } else {
                    String catalog = table.getDatabaseName();
                    String schema = table.getSchemaName();
                    if (catalog != null && !catalog.isEmpty()) {
                        dialect.quoteIdentifierWith(catalog, builder, IdentifierQuotingPolicy.ALWAYS);
                        builder.append('.');
                    }
                    if (schema != null && !schema.isEmpty()) {
                        dialect.quoteIdentifierWith(schema, builder, IdentifierQuotingPolicy.ALWAYS);
                        builder.append('.');
                    }
                    dialect.quoteIdentifierWith(name, builder, IdentifierQuotingPolicy.ALWAYS);
                    builder.append('.');
                }
            }
        }
        dialect.quoteIdentifierWith(tableColumn.getColumnName(), builder, IdentifierQuotingPolicy.ALWAYS);

        if (tableColumn.getArrayConstructor() != null) {
            tableColumn.getArrayConstructor().accept(this, context);
        }

        if (tableColumn.getCommentText() != null) {
            builder.append(" /* ").append(tableColumn.getCommentText()).append(" */");
        }

        return builder;
    }

    // String Literal Quoting

    @Override
    public <S> StringBuilder visit(StringValue stringValue, S context) {
        if (stringValue.getPrefix() != null) {
            builder.append(stringValue.getPrefix());
        }
        dialect.quoteStringLiteral(builder, stringValue.getValue());
        return builder;
    }

    // Date/Time/Timestamp Literal Quoting

    @Override
    public <S> StringBuilder visit(DateValue dateValue, S context) {
        dialect.quoteDateLiteral(builder, dateValue.getValue().toString());
        return builder;
    }

    @Override
    public <S> StringBuilder visit(TimeValue timeValue, S context) {
        dialect.quoteTimeLiteral(builder, timeValue.getValue().toString());
        return builder;
    }

    @Override
    public <S> StringBuilder visit(TimestampValue timestampValue, S context) {
        dialect.quoteTimestampLiteral(builder, timestampValue.getValue().toString());
        return builder;
    }

    // Numeric Literal Formatting

    @Override
    public <S> StringBuilder visit(LongValue longValue, S context) {
        dialect.quoteNumericLiteral(builder, longValue.getStringValue());
        return builder;
    }

    @Override
    public <S> StringBuilder visit(DoubleValue doubleValue, S context) {
        String valueString = doubleValue.toString();
        if (dialect.needsExponent(doubleValue.getValue(), valueString)) {
            valueString += "E0";
        }
        dialect.quoteNumericLiteral(builder, valueString);
        return builder;
    }

    // Expressions the parser's deparser writes with toString(): written here part by part,
    // so that each name is quoted by the dialect and each literal is written by it

    @Override
    public <S> StringBuilder visit(IsDistinctExpression isDistinct, S context) {
        isDistinct.getLeftExpression().accept(this, context);
        builder.append(isDistinct.getStringExpression());
        isDistinct.getRightExpression().accept(this, context);
        return builder;
    }

    @Override
    public <S> StringBuilder visit(CollateExpression collate, S context) {
        collate.getLeftExpression().accept(this, context);
        builder.append(" COLLATE ");
        dialect.quoteIdentifierWith(unquoted(collate.getCollate()), builder, IdentifierQuotingPolicy.ALWAYS);
        return builder;
    }

    @Override
    public <S> StringBuilder visit(KeepExpression keep, S context) {
        builder.append("KEEP (").append(keep.getName().toUpperCase(java.util.Locale.ROOT)).append(' ')
                .append(keep.isFirst() ? "FIRST" : "LAST").append(" ORDER BY ");
        orderBy(keep.getOrderByElements(), context);
        builder.append(')');
        return builder;
    }

    @Override
    public <S> StringBuilder visit(JsonExpression json, S context) {
        json.getExpression().accept(this, context);
        for (Map.Entry<Expression, String> ident : json.getIdentList()) {
            builder.append(' ').append(ident.getValue().trim()).append(' ');
            ident.getKey().accept(this, context);
        }
        return builder;
    }

    @Override
    public <S> StringBuilder visit(JsonOperator json, S context) {
        json.getLeftExpression().accept(this, context);
        builder.append(' ').append(json.getStringExpression().trim()).append(' ');
        json.getRightExpression().accept(this, context);
        return builder;
    }

    @Override
    public <S> StringBuilder visit(FullTextSearch search, S context) {
        builder.append("MATCH (");
        Iterator<net.sf.jsqlparser.schema.Column> columns = search.getMatchColumns().iterator();
        while (columns.hasNext()) {
            columns.next().accept(this, context);
            if (columns.hasNext()) {
                builder.append(", ");
            }
        }
        builder.append(") AGAINST (");
        search.getAgainstValue().accept(this, context);
        if (search.getSearchModifier() != null) {
            builder.append(' ').append(search.getSearchModifier());
        }
        builder.append(')');
        return builder;
    }

    @Override
    public <S> StringBuilder visit(OracleHierarchicalExpression hierarchical, S context) {
        if (hierarchical.isConnectFirst()) {
            connectBy(hierarchical, context);
            startWith(hierarchical, context);
        } else {
            startWith(hierarchical, context);
            connectBy(hierarchical, context);
        }
        return builder;
    }

    private <S> void startWith(OracleHierarchicalExpression hierarchical, S context) {
        if (hierarchical.getStartExpression() != null) {
            builder.append(" START WITH ");
            hierarchical.getStartExpression().accept(this, context);
        }
    }

    private <S> void connectBy(OracleHierarchicalExpression hierarchical, S context) {
        builder.append(" CONNECT BY ");
        if (hierarchical.isNoCycle()) {
            builder.append("NOCYCLE ");
        }
        hierarchical.getConnectExpression().accept(this, context);
    }

    /** An ORDER BY list, each expression written by this deparser. */
    <S> void orderBy(List<OrderByElement> elements, S context) {
        Iterator<OrderByElement> iterator = elements.iterator();
        while (iterator.hasNext()) {
            OrderByElement element = iterator.next();
            if (element.getWithFill() != null) {
                throw new IllegalStateException("ORDER BY ... WITH FILL cannot be written");
            }
            element.getExpression().accept(this, context);
            if (!element.isAsc()) {
                builder.append(" DESC");
            } else if (element.isAscDescPresent()) {
                builder.append(" ASC");
            }
            if (element.getNullOrdering() == OrderByElement.NullOrdering.NULLS_FIRST) {
                builder.append(" NULLS FIRST");
            } else if (element.getNullOrdering() == OrderByElement.NullOrdering.NULLS_LAST) {
                builder.append(" NULLS LAST");
            }
            if (iterator.hasNext()) {
                builder.append(", ");
            }
        }
    }

    private static final java.util.regex.Pattern PLAIN_IDENTIFIER = java.util.regex.Pattern
            .compile("[A-Za-z_][A-Za-z0-9_$]*");

    /**
     * An alias as it is written: a plain identifier as the query wrote it, anything else
     * read without its quotes and quoted by the dialect, so that every database reads it
     * as one name.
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

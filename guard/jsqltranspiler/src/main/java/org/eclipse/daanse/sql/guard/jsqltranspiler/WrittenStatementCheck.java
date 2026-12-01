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
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import org.eclipse.daanse.sql.dialect.api.Dialect;
import org.eclipse.daanse.sql.dialect.api.IdentifierQuotingPolicy;

import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.AnalyticExpression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SetOperationList;

/**
 * The last check of the guard: the text it is about to return is read again, as the
 * database reads it, and must hold what the guard checked and nothing else. The same string
 * literals with the same values, the same columns, tables, queries and functions; and every
 * column name quoted by the dialect, so that the database resolves the name the guard did.
 *
 * Whatever wrote a part of the statement without the dialect (a node the deparser prints as
 * the parser does, a literal written as the query wrote it) changes how the text reads where
 * a quote or a backslash means something else to the database, and is caught here.
 */
final class WrittenStatementCheck {

    private WrittenStatementCheck() {
    }

    /**
     * @param written the text the guard is about to return
     * @param checked the statement the guard checked and deparsed into {@code written}
     * @throws StatementPolicy.RefusedException when the text reads otherwise
     */
    static void check(String written, Statement checked, Dialect dialect) {
        boolean backslash = dialect.backslashEscapesInStringLiterals();
        Statement read;
        try {
            Statements statements = CCJSqlParserUtil.parseStatements(written,
                    parser -> parser.withBackslashEscapeCharacter(backslash));
            if (statements == null || statements.size() != 1 || !(statements.get(0) instanceof Select)) {
                throw new StatementPolicy.RefusedException("The written statement is not one query.");
            }
            read = statements.get(0);
        } catch (JSQLParserException e) {
            throw new StatementPolicy.RefusedException("The written statement cannot be read again.");
        }
        List<String> expected = parts(checked, false, backslash);
        List<String> found = parts(read, true, backslash);
        if (!expected.equals(found)) {
            throw new StatementPolicy.RefusedException("The written statement does not read as the checked one.");
        }
        String quote = dialect.quoteIdentifierWith("x", IdentifierQuotingPolicy.ALWAYS).substring(0, 1);
        AstWalk.walk(read, node -> {
            if (node instanceof Column column && !isQuoted(column.getColumnName(), quote)) {
                throw new StatementPolicy.RefusedException(
                        "The written statement names column " + column.getColumnName() + " unquoted.");
            }
        });
    }

    private static boolean isQuoted(String name, String quote) {
        return name != null && name.length() >= 2 && name.startsWith(quote)
                && name.endsWith("[".equals(quote) ? "]" : quote);
    }

    /** The parts of a statement that its meaning rests on, sorted. */
    static List<String> parts(Statement statement, boolean asRead, boolean backslash) {
        List<String> parts = new ArrayList<>();
        AstWalk.walk(statement, node -> {
            if (node instanceof StringValue literal) {
                // E'...' is only a way of writing a literal; N and B change its type
                String prefix = literal.getPrefix() == null ? "" : literal.getPrefix().toUpperCase(Locale.ROOT);
                parts.add("literal " + ("E".equals(prefix) ? "" : prefix) + ":"
                        + (asRead ? value(literal, backslash) : literal.getValue()));
            } else if (node instanceof Column column) {
                parts.add("column " + WrittenNames.unquoted(column.getColumnName()));
            } else if (node instanceof Table table && table.getName() != null) {
                List<String> names = new ArrayList<>();
                for (String part : table.getNameParts()) {
                    if (part != null && !part.isEmpty()) {
                        names.add(WrittenNames.unquoted(part));
                    }
                }
                parts.add("table " + String.join(".", names));
            } else if (node instanceof PlainSelect) {
                parts.add("select");
            } else if (node instanceof SetOperationList setOperation) {
                parts.add("set operation " + setOperation.getSelects().size());
            } else if (node instanceof AnalyticExpression analytic) {
                parts.add("function " + CanonicalNames.lower(analytic.getName()));
            } else if (node instanceof Function function) {
                parts.add("function " + CanonicalNames.lower(function.getName()));
            } else if (node instanceof LongValue number) {
                parts.add("number " + number.getStringValue());
            }
        });
        Collections.sort(parts);
        return parts;
    }

    /** The value of a literal as the database reads the text the guard wrote. */
    private static String value(StringValue literal, boolean backslash) {
        String raw = literal.getValue() == null ? "" : literal.getValue();
        boolean escapes = backslash || "E".equalsIgnoreCase(literal.getPrefix());
        StringBuilder value = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\'' && i + 1 < raw.length() && raw.charAt(i + 1) == '\'') {
                value.append('\'');
                i++;
            } else if (escapes && c == '\\' && i + 1 < raw.length()
                    && (raw.charAt(i + 1) == '\\' || raw.charAt(i + 1) == '\'')) {
                value.append(raw.charAt(i + 1));
                i++;
            } else {
                value.append(c);
            }
        }
        return value.toString();
    }
}

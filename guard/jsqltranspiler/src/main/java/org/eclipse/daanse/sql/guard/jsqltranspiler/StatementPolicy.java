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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import net.sf.jsqlparser.expression.Alias;
import net.sf.jsqlparser.expression.AllValue;
import net.sf.jsqlparser.expression.AnalyticExpression;
import net.sf.jsqlparser.expression.AnyComparisonExpression;
import net.sf.jsqlparser.expression.ArrayConstructor;
import net.sf.jsqlparser.expression.ArrayExpression;
import net.sf.jsqlparser.expression.BooleanValue;
import net.sf.jsqlparser.expression.CaseExpression;
import net.sf.jsqlparser.expression.CastExpression;
import net.sf.jsqlparser.expression.CollateExpression;
import net.sf.jsqlparser.expression.ConnectByPriorOperator;
import net.sf.jsqlparser.expression.ConnectByRootOperator;
import net.sf.jsqlparser.expression.DateTimeLiteralExpression;
import net.sf.jsqlparser.expression.DateUnitExpression;
import net.sf.jsqlparser.expression.DateValue;
import net.sf.jsqlparser.expression.DoubleValue;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExtractExpression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.HexValue;
import net.sf.jsqlparser.expression.IntervalExpression;
import net.sf.jsqlparser.expression.JsonAggregateFunction;
import net.sf.jsqlparser.expression.JsonExpression;
import net.sf.jsqlparser.expression.JsonFunction;
import net.sf.jsqlparser.expression.KeepExpression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.MySQLGroupConcat;
import net.sf.jsqlparser.expression.NotExpression;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.OracleHierarchicalExpression;
import net.sf.jsqlparser.expression.OverlapsCondition;
import net.sf.jsqlparser.expression.Parenthesis;
import net.sf.jsqlparser.expression.RowConstructor;
import net.sf.jsqlparser.expression.RowGetExpression;
import net.sf.jsqlparser.expression.SignedExpression;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.TimeKeyExpression;
import net.sf.jsqlparser.expression.TimeValue;
import net.sf.jsqlparser.expression.TimestampValue;
import net.sf.jsqlparser.expression.TimezoneExpression;
import net.sf.jsqlparser.expression.TranscodingFunction;
import net.sf.jsqlparser.expression.TrimFunction;
import net.sf.jsqlparser.expression.WhenClause;
import net.sf.jsqlparser.expression.WindowDefinition;
import net.sf.jsqlparser.expression.XMLSerializeExpr;
import net.sf.jsqlparser.expression.operators.arithmetic.Addition;
import net.sf.jsqlparser.expression.operators.arithmetic.BitwiseAnd;
import net.sf.jsqlparser.expression.operators.arithmetic.BitwiseLeftShift;
import net.sf.jsqlparser.expression.operators.arithmetic.BitwiseOr;
import net.sf.jsqlparser.expression.operators.arithmetic.BitwiseRightShift;
import net.sf.jsqlparser.expression.operators.arithmetic.BitwiseXor;
import net.sf.jsqlparser.expression.operators.arithmetic.Concat;
import net.sf.jsqlparser.expression.operators.arithmetic.Division;
import net.sf.jsqlparser.expression.operators.arithmetic.Exponentiation;
import net.sf.jsqlparser.expression.operators.arithmetic.IntegerDivision;
import net.sf.jsqlparser.expression.operators.arithmetic.Modulo;
import net.sf.jsqlparser.expression.operators.arithmetic.Multiplication;
import net.sf.jsqlparser.expression.operators.arithmetic.Subtraction;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.conditional.XorExpression;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.ContainedBy;
import net.sf.jsqlparser.expression.operators.relational.Contains;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ExistsExpression;
import net.sf.jsqlparser.expression.operators.relational.ExpressionList;
import net.sf.jsqlparser.expression.operators.relational.FullTextSearch;
import net.sf.jsqlparser.expression.operators.relational.GreaterThan;
import net.sf.jsqlparser.expression.operators.relational.GreaterThanEquals;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.IsBooleanExpression;
import net.sf.jsqlparser.expression.operators.relational.IsDistinctExpression;
import net.sf.jsqlparser.expression.operators.relational.IsJsonExpression;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.expression.operators.relational.IsUnknownExpression;
import net.sf.jsqlparser.expression.operators.relational.JsonOperator;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.Matches;
import net.sf.jsqlparser.expression.operators.relational.MemberOfExpression;
import net.sf.jsqlparser.expression.operators.relational.MinorThan;
import net.sf.jsqlparser.expression.operators.relational.MinorThanEquals;
import net.sf.jsqlparser.expression.operators.relational.NotEqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.expression.operators.relational.RegExpMatchOperator;
import net.sf.jsqlparser.expression.operators.relational.SimilarToExpression;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.SetOperationList;

/**
 * What a statement may contain, decided by the kind of each node before anything is
 * resolved. An expression of a kind not listed here is refused: a new syntax of the parser,
 * or one of a database, reaches the database only once it is listed. Syntax that calls a
 * function or an operator of the database goes through the function whitelist under a fixed
 * name. String literals are read here once, by the guard's own rules, so that the dialect
 * writes each of them again; a literal form the guard does not read as every database does
 * is refused.
 */
final class StatementPolicy {

    /** The most branches one set operation may have. */
    static final int MAX_SET_OPERATION_BRANCHES = 64;

    /** The most FROM items, joins included, one SELECT may have. */
    static final int MAX_FROM_ITEMS = 32;

    /** The most nodes a statement may have. */
    static final int MAX_NODES = 50_000;

    /** A statement the policy refuses. */
    static sealed class RefusedException extends RuntimeException permits DisallowedFunctionException {
        private static final long serialVersionUID = 1L;

        RefusedException(String message) {
            super(message);
        }
    }

    /** A call of a function or operator the whitelist does not name. */
    static final class DisallowedFunctionException extends RefusedException {
        private static final long serialVersionUID = 1L;

        DisallowedFunctionException(String name) {
            super("Query has disallowed functions.");
            this.name = name;
        }

        final String name;
    }

    /** Expressions that read only their operands. */
    private static final Set<Class<?>> PLAIN = Set.of(Column.class, LongValue.class, DoubleValue.class,
            HexValue.class, NullValue.class, DateValue.class, TimeValue.class, TimestampValue.class,
            BooleanValue.class, AllValue.class, AllColumns.class, AllTableColumns.class, SignedExpression.class,
            NotExpression.class, Parenthesis.class, ParenthesedExpressionList.class, ExpressionList.class,
            RowConstructor.class, CaseExpression.class, WhenClause.class, AndExpression.class, OrExpression.class,
            XorExpression.class, Addition.class, Subtraction.class, Multiplication.class, Division.class,
            IntegerDivision.class, Modulo.class, Concat.class, BitwiseAnd.class, BitwiseOr.class, BitwiseXor.class,
            BitwiseLeftShift.class, BitwiseRightShift.class, Exponentiation.class, EqualsTo.class,
            NotEqualsTo.class, GreaterThan.class, GreaterThanEquals.class, MinorThan.class, MinorThanEquals.class,
            Between.class, InExpression.class, ExistsExpression.class, AnyComparisonExpression.class,
            IsNullExpression.class, IsBooleanExpression.class, IsDistinctExpression.class,
            IsUnknownExpression.class, OverlapsCondition.class, KeepExpression.class, ConnectByPriorOperator.class,
            OracleHierarchicalExpression.class, DateUnitExpression.class, PlainSelect.class,
            SetOperationList.class, ParenthesedSelect.class, StringValue.class, CastExpression.class,
            TimeKeyExpression.class, DateTimeLiteralExpression.class, IntervalExpression.class,
            LikeExpression.class, Function.class, AnalyticExpression.class, JsonFunction.class,
            JsonAggregateFunction.class);

    /** Syntax that calls a function or operator of the database, by the name the whitelist knows it. */
    private static final Map<Class<?>, String> FUNCTION_LIKE = Map.ofEntries(Map.entry(TrimFunction.class, "trim"),
            Map.entry(ExtractExpression.class, "extract"), Map.entry(XMLSerializeExpr.class, "xmlserialize"),
            Map.entry(ConnectByRootOperator.class, "connect_by_root"),
            Map.entry(TimezoneExpression.class, "at_time_zone"), Map.entry(CollateExpression.class, "collate"),
            Map.entry(FullTextSearch.class, "match_against"), Map.entry(Matches.class, "match"),
            Map.entry(RegExpMatchOperator.class, "regexp"), Map.entry(SimilarToExpression.class, "similar_to"),
            Map.entry(JsonExpression.class, "json_operator"), Map.entry(JsonOperator.class, "json_operator"),
            Map.entry(Contains.class, "json_operator"), Map.entry(ContainedBy.class, "json_operator"),
            Map.entry(ArrayExpression.class, "array_index"), Map.entry(ArrayConstructor.class, "array"),
            Map.entry(RowGetExpression.class, "field_access"), Map.entry(TranscodingFunction.class, "convert"),
            Map.entry(MySQLGroupConcat.class, "group_concat"), Map.entry(MemberOfExpression.class, "member_of"),
            Map.entry(IsJsonExpression.class, "is_json"));

    /** Types a cast may name: the plain SQL types, without a schema. */
    private static final Set<String> CAST_TYPES = Set.of("int", "integer", "smallint", "bigint", "tinyint",
            "mediumint", "int2", "int4", "int8", "decimal", "numeric", "dec", "number", "real", "float", "float4",
            "float8", "double", "double precision", "char", "character", "varchar", "character varying",
            "varchar2", "nvarchar2", "nchar", "nvarchar", "national character", "national character varying",
            "text", "string", "date", "time", "timestamp", "datetime", "datetime2", "timestamptz",
            "timestamp with time zone", "timestamp without time zone", "time with time zone",
            "time without time zone", "boolean", "bool", "bit", "signed", "unsigned", "signed integer",
            "unsigned integer", "binary", "varbinary", "bytea", "uuid", "interval");

    private static final Set<String> TIME_KEYS = Set.of("CURRENT_DATE", "CURRENT_TIME", "CURRENT_TIMESTAMP",
            "LOCALTIME", "LOCALTIMESTAMP");

    private static final Pattern PLAIN_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*");
    private static final Pattern DATE_TIME_LITERAL = Pattern.compile("'[0-9 :.+\\-TZ]*'");
    private static final Pattern INTERVAL_PARAMETER = Pattern.compile("'?[0-9A-Za-z :.+\\-]*'?");
    private static final Pattern CAST_ARGUMENT = Pattern.compile("[0-9]+|max|MAX");

    private final Predicate<String> whitelisted;
    private final List<String> disallowed = new ArrayList<>();
    private int nodes;

    private StatementPolicy(Predicate<String> whitelisted) {
        this.whitelisted = whitelisted;
    }

    /**
     * Checks every node of a statement and reads every string literal once, so that it is
     * written by the dialect.
     *
     * @return the functions and operators the statement calls that the whitelist does not
     *         name; the caller refuses the statement for them once it has reported the names
     *         that are not in the catalog, which go first
     * @throws RefusedException when the statement holds something else the guard does not allow
     */
    static List<String> check(Statement statement, Predicate<String> whitelisted) {
        StatementPolicy policy = new StatementPolicy(whitelisted);
        AstWalk.walk(statement, policy::node);
        return policy.disallowed;
    }

    private void node(Object node) {
        if (++nodes > MAX_NODES) {
            throw new RefusedException("Statement is too large.");
        }
        if (node instanceof SetOperationList setOperation
                && setOperation.getSelects().size() > MAX_SET_OPERATION_BRANCHES) {
            throw new RefusedException("Statement has too many set operation branches.");
        }
        if (node instanceof PlainSelect select) {
            int items = (select.getFromItem() != null ? 1 : 0)
                    + (select.getJoins() != null ? select.getJoins().size() : 0);
            if (items > MAX_FROM_ITEMS) {
                throw new RefusedException("Statement reads too many tables.");
            }
        }
        if (node instanceof Table table) {
            table(table);
        }
        if (node instanceof WindowDefinition window && window.getWindowName() != null) {
            plainIdentifier(window.getWindowName(), "window name");
        }
        if (node instanceof Expression expression) {
            expression(expression);
        }
    }

    private void table(Table table) {
        @SuppressWarnings("unchecked")
        List<String> delimiters = (List<String>) AstWalk.field(table, "partDelimiters");
        if (delimiters != null && delimiters.stream().anyMatch(d -> !".".equals(d))) {
            throw new RefusedException("A table name may only be divided by dots.");
        }
        if (table.getNameParts().stream().anyMatch(part -> part != null && part.indexOf('@') >= 0)) {
            throw new RefusedException("A table name may not name a database link.");
        }
        for (String part : List.of("timeTravelStr", "timeTravelStrAfterAlias", "sampleClause", "pivot", "unpivot",
                "mysqlHints", "sqlServerHints")) {
            if (AstWalk.field(table, part) != null) {
                throw new RefusedException("A table reference may not carry " + part + ".");
            }
        }
        if (Boolean.TRUE.equals(AstWalk.field(table, "tableVariable"))) {
            throw new RefusedException("A table variable is not allowed.");
        }
        Alias alias = table.getAlias();
        if (alias != null && alias.getAliasColumns() != null && !alias.getAliasColumns().isEmpty()) {
            throw new RefusedException("A table alias may not rename its columns.");
        }
    }

    private void expression(Expression expression) {
        Class<?> type = expression.getClass();
        String functionLike = FUNCTION_LIKE.get(type);
        if (functionLike != null) {
            allow(functionLike);
            if (expression instanceof ExtractExpression extract) {
                plainIdentifier(extract.getName(), "unit of EXTRACT");
            } else if (expression instanceof RowGetExpression rowGet) {
                plainIdentifier(rowGet.getColumnName(), "field name");
            }
            return;
        }
        if (!PLAIN.contains(type)) {
            throw new RefusedException("The guard does not allow " + type.getSimpleName() + ".");
        }
        if (expression instanceof StringValue literal) {
            literal(literal);
        } else if (expression instanceof CastExpression cast) {
            cast(cast);
        } else if (expression instanceof TimeKeyExpression timeKey) {
            String key = timeKey.getStringValue().replace("()", "").trim().toUpperCase(Locale.ROOT);
            if (!TIME_KEYS.contains(key)) {
                throw new RefusedException("The guard does not allow " + timeKey.getStringValue() + ".");
            }
        } else if (expression instanceof DateTimeLiteralExpression literal) {
            if (literal.getValue() == null || !DATE_TIME_LITERAL.matcher(literal.getValue()).matches()) {
                throw new RefusedException("A date or time literal must hold a date or time.");
            }
        } else if (expression instanceof IntervalExpression interval) {
            if (interval.getParameter() != null
                    && !INTERVAL_PARAMETER.matcher(interval.getParameter()).matches()) {
                throw new RefusedException("An interval literal must hold a number and a unit.");
            }
            if (interval.getIntervalType() != null) {
                plainIdentifier(interval.getIntervalType().replace(" ", "_"), "interval unit");
            }
        } else if (expression instanceof LikeExpression like) {
            switch (like.getLikeKeyWord()) {
            case LIKE, ILIKE -> {
            }
            case SIMILAR_TO -> allow("similar_to");
            case GLOB -> allow("glob");
            case REGEXP, RLIKE, REGEXP_LIKE, MATCH_REGEXP -> allow("regexp");
            default -> allow("match");
            }
        } else if (expression instanceof AnalyticExpression analytic) {
            allow(analytic.getName());
            if (analytic.getWindowName() != null) {
                plainIdentifier(analytic.getWindowName(), "window name");
            }
        } else if (expression instanceof Function function) {
            allow(function.getName());
        } else if (expression instanceof JsonFunction json) {
            allow(json.getType().name());
        } else if (expression instanceof JsonAggregateFunction json) {
            allow(json.getType().name());
        } else if (expression instanceof KeepExpression keep) {
            if (keep.getName() == null || !"DENSE_RANK".equalsIgnoreCase(keep.getName())) {
                throw new RefusedException("KEEP takes DENSE_RANK only.");
            }
        }
    }

    private void allow(String name) {
        if (name == null || !whitelisted.test(name)) {
            disallowed.add(String.valueOf(name));
        }
    }

    private static void plainIdentifier(String name, String what) {
        if (name == null || !PLAIN_IDENTIFIER.matcher(name).matches()) {
            throw new RefusedException("A " + what + " must be a plain identifier.");
        }
    }

    /**
     * Reads a string literal as the guard parsed it and keeps only its value, which the
     * dialect then writes again. A plain literal reads {@code ''} as one quote and a
     * backslash as an ordinary character; a dollar-quoted literal reads everything between
     * its delimiters. A literal with a prefix the guard does not read as every database does
     * ({@code E}, {@code U&}, {@code R}, {@code Q}, a character set) is refused.
     */
    private static void literal(StringValue literal) {
        String quote = literal.getQuoteStr();
        String prefix = literal.getPrefix();
        String raw = literal.getValue() == null ? "" : literal.getValue();
        String value;
        if (quote != null && quote.startsWith("$")) {
            if (prefix != null) {
                throw new RefusedException("A dollar-quoted literal takes no prefix.");
            }
            value = raw;
        } else if (quote == null || "'".equals(quote)) {
            if (prefix == null || "N".equalsIgnoreCase(prefix)) {
                value = raw.replace("''", "'");
            } else if ("B".equalsIgnoreCase(prefix) && raw.matches("[01]*")) {
                value = raw;
            } else {
                throw new RefusedException("A string literal with the prefix " + prefix + " is not allowed.");
            }
        } else {
            throw new RefusedException("A string literal in " + quote + " is not allowed.");
        }
        if (value.indexOf('\u0000') >= 0) {
            throw new RefusedException("A string literal may not hold a NUL character.");
        }
        literal.setValue(value);
        literal.setQuoteStr("'");
        if (prefix != null) {
            literal.setPrefix(prefix.toUpperCase(Locale.ROOT));
        }
    }

    private static void cast(CastExpression cast) {
        if (cast.getColDataType() == null) {
            throw new RefusedException("A cast must name its type.");
        }
        var type = cast.getColDataType();
        // the parser keeps the arguments in the type's name: "varchar (10)", "decimal (10, 2)"
        String written = type.getDataType() == null ? "" : type.getDataType().trim();
        String name = written;
        List<String> arguments = new ArrayList<>();
        int open = written.indexOf('(');
        if (open >= 0) {
            if (!written.endsWith(")")) {
                throw new RefusedException("A cast to " + type + " is not allowed.");
            }
            name = written.substring(0, open);
            arguments.addAll(List.of(written.substring(open + 1, written.length() - 1).split(",")));
        }
        if (type.getArgumentsStringList() != null) {
            arguments.addAll(type.getArgumentsStringList());
        }
        name = name.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        if (!CAST_TYPES.contains(name) || type.getCharacterSet() != null
                || (type.getArrayData() != null && !type.getArrayData().isEmpty())) {
            throw new RefusedException("A cast to " + type + " is not allowed.");
        }
        for (String argument : arguments) {
            if (!CAST_ARGUMENT.matcher(argument.trim()).matches()) {
                throw new RefusedException("A cast to " + type + " is not allowed.");
            }
        }
    }
}

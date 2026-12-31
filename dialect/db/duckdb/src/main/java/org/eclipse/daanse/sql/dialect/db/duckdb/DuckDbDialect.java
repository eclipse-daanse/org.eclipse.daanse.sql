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
*/
package org.eclipse.daanse.sql.dialect.db.duckdb;

import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.api.IdentifierCaseFolding;
import org.eclipse.daanse.sql.dialect.api.generator.AggregationGenerator;
import org.eclipse.daanse.sql.dialect.api.generator.BulkLoadGenerator;
import org.eclipse.daanse.sql.dialect.api.generator.KnownFunction;
import org.eclipse.daanse.sql.dialect.api.generator.PaginationGenerator;

import java.nio.file.Path;
import java.sql.JDBCType;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;
import org.eclipse.daanse.sql.dialect.api.generator.AttachGenerator;
import org.eclipse.daanse.sql.dialect.api.generator.ConsistentReadGenerator;
import org.eclipse.daanse.sql.dialect.api.generator.MergeGenerator;

import org.eclipse.daanse.sql.dialect.api.generator.PaginationGenerator.PagingParam;
import org.eclipse.daanse.sql.dialect.api.generator.PaginationGenerator.PreparedPaging;
import org.eclipse.daanse.sql.dialect.api.generator.TableStatisticsGenerator;
import org.eclipse.daanse.sql.dialect.db.common.AbstractJdbcDialect;
import org.eclipse.daanse.sql.dialect.db.common.DialectUtil;
import org.eclipse.daanse.sql.model.schema.ColumnMetaData;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.eclipse.daanse.sql.model.sql.BitOperation;
import org.eclipse.daanse.sql.model.sql.OrderedColumn;

/**
 * Dialect for DuckDB (embedded, Postgres-flavored ANSI analytical database).
 *
 * <p>DuckDB tracks PostgreSQL syntax closely: identifiers are quoted with
 * double quotes (the ANSI default reported by the driver), identifier matching
 * is case-insensitive but case-preserving, and {@code LIMIT n OFFSET m},
 * {@code ORDER BY ... NULLS FIRST/LAST} and {@code GROUPING SETS} /
 * {@code ROLLUP} / {@code CUBE} are all documented core features. Those are
 * the only capabilities this dialect pins; everything else inherits the
 * conservative ANSI defaults of {@link AbstractJdbcDialect}.
 *
 * <p>Regular expressions in {@code WHERE} are supported via the documented
 * {@code regexp_matches(string, pattern[, options])} scalar function (RE2
 * engine). See {@link #generateRegularExpression(String, String)} for the
 * Java-regex translation choices.
 *
 * <p>Capabilities deliberately left at their conservative inherited defaults
 * (DuckDB may well support them, but they are not needed and not verified
 * here):
 * <ul>
 * <li>{@code supportsMultiValueInExpr()} — row-value {@code IN} lists are not
 * relied upon.</li>
 * <li>{@code allowsCompoundCountDistinct()} — multi-column
 * {@code COUNT(DISTINCT a, b)} stays disabled.</li>
 * <li>{@code FETCH NEXT ... ROWS ONLY} pagination — DuckDB documents
 * {@code LIMIT/OFFSET}; the ANSI fetch-first form is not assumed, hence the
 * explicit {@link #paginationGenerator()} override.</li>
 * </ul>
 */
public class DuckDbDialect extends AbstractJdbcDialect {

    private static final String SUPPORTED_PRODUCT_NAME = "DUCKDB";

    /**
     * {@code SMALLINT}.
     *
     * <p>
     * DuckDB has a native BOOLEAN, and it is still the wrong choice here: the
     * consumers read boolean levels back with {@code ResultSet.getInt}, and
     * DuckDB answers a native boolean column with the string "true", which
     * {@code getInt} rejects. SMALLINT is what the legacy loader used, for the
     * same reason.
     */
    @Override
    public String booleanTypeName() {
        return "SMALLINT";
    }

    /**
     * Long text is {@code VARCHAR}, binary {@code BLOB}: DuckDB knows no {@code CLOB}, and its {@code VARCHAR} has no
     * length limit, so a large object of text is a plain {@code VARCHAR} (the CWM structure of Adventure Works DW
     * declares {@code nvarchar(max)} and {@code xml} as national large objects, its images as binary ones).
     */
    @Override
    public String nativeType(ColumnMetaData meta) {
        JDBCType type = meta.dataType();
        if (type == null) {
            return super.nativeType(meta);
        }
        return switch (type) {
        case CLOB, NCLOB, LONGVARCHAR, LONGNVARCHAR -> "VARCHAR";
        case BLOB, BINARY, VARBINARY, LONGVARBINARY -> "BLOB";
        default -> super.nativeType(meta);
        };
    }

    private volatile PaginationGenerator cachedPaginationGenerator;
    private volatile MergeGenerator cachedMergeGenerator;

    /** JDBC-free constructor for SQL generation. */
    public DuckDbDialect() {
        super(DialectInitData.ansiDefaults());
    }

    /** Construct from a captured snapshot — the canonical entry point. */
    public DuckDbDialect(DialectInitData init) {
        super(init);
    }

    @Override
    public String name() {
        return SUPPORTED_PRODUCT_NAME.toLowerCase();
    }

    /**
     * DuckDB has no {@code ALTER TABLE ... ADD CONSTRAINT ... FOREIGN KEY}; its
     * foreign keys are declared in {@code CREATE TABLE}.
     */
    @Override
    public boolean supportsAddForeignKeyConstraint() {
        return false;
    }

    /**
     * DuckDB adds a unique constraint to an existing table only while no other table refers to it,
     * so its unique constraints are declared in {@code CREATE TABLE}.
     */
    @Override
    public boolean supportsAddUniqueConstraint() {
        return false;
    }

    /** DuckDB cannot add a check to an existing table; its checks are declared in {@code CREATE TABLE}. */
    @Override
    public boolean supportsAddCheckConstraint() {
        return false;
    }

    /**
     * DuckDB knows only {@code NO ACTION} and {@code RESTRICT} on a foreign key. {@code CASCADE},
     * {@code SET NULL} and {@code SET DEFAULT} cannot be written and are left out, so such a key
     * behaves as {@code NO ACTION}.
     */
    @Override
    public String foreignKeyClause(String constraintName, List<String> fkColumns, TableReference referencedTable,
            List<String> referencedColumns, String onDelete, String onUpdate) {
        return super.foreignKeyClause(constraintName, fkColumns, referencedTable, referencedColumns,
                knownAction(onDelete), knownAction(onUpdate));
    }

    private static String knownAction(String action) {
        return action != null && (action.equalsIgnoreCase("NO ACTION") || action.equalsIgnoreCase("RESTRICT"))
                ? action.toUpperCase(Locale.ROOT)
                : null;
    }

    /**
     * DuckDB matches unquoted identifiers case-insensitively but preserves the
     * case they were created with — no automatic folding.
     */
    @Override
    public IdentifierCaseFolding caseFolding() {
        return IdentifierCaseFolding.PRESERVE;
    }

    /**
     * DuckDB supports regular-expression predicates in {@code WHERE} through the
     * documented {@code regexp_matches()} scalar function.
     */
    @Override
    public boolean allowsRegularExpressionInWhereClause() {
        return true;
    }

    /**
     * duckdb_jdbc silently ignores {@link java.sql.Statement#setMaxRows(int)}, so the
     * drill-through row limit must be rendered into the SQL as {@code LIMIT n}
     * (same treatment as ClickHouse).
     */
    @Override
    public boolean requiresDrillthroughMaxRowsInLimit() {
        return true;
    }

    /**
     * Translate a Java regex into a DuckDB {@code regexp_matches} predicate.
     *
     * <p>Semantics and translation choices (kept deliberately in line with the
     * MySQL/PostgreSQL generators so native and non-native evaluation agree on
     * the engine's {@code .*}-wrapped MATCHES patterns):
     * <ul>
     * <li>{@code regexp_matches(string, pattern[, options])} is DuckDB's
     * documented partial-match predicate (true if the pattern matches anywhere
     * in the string) — the same contains-semantics as MySQL {@code REGEXP} and
     * PostgreSQL {@code ~} used by those dialects' generators.</li>
     * <li>A leading Java {@code (?i)} embedded flag is extracted and passed as
     * the documented {@code 'i'} (case-insensitive) options argument instead of
     * being left inline.</li>
     * <li>DuckDB's regex engine is RE2, which does not support Java's
     * {@code \Q…\E} literal quoting — quoted sections are unescaped the same
     * way the MySQL generator does.</li>
     * <li>A {@code source IS NOT NULL AND} guard is prepended, matching the
     * other generators, so NULL captions never match.</li>
     * <li>If the input is not a valid Java regex the translation is refused
     * (empty result), which makes the engine fall back to non-native
     * evaluation.</li>
     * </ul>
     */
    @Override
    public Optional<String> generateRegularExpression(String source, String javaRegex) {
        try {
            Pattern.compile(javaRegex);
        } catch (PatternSyntaxException e) {
            // Not a valid Java regex. Too risky to continue.
            return Optional.empty();
        }
        javaRegex = DialectUtil.cleanUnicodeAwareCaseFlag(javaRegex);
        StringBuilder mappedFlags = new StringBuilder();
        String[][] mapping = new String[][] { { "i", "i" } };
        javaRegex = extractEmbeddedFlags(javaRegex, mapping, mappedFlags);
        // RE2 has no \Q...\E support: unescape quoted sections (same as MySqlDialect).
        final Matcher escapeMatcher = DialectUtil.ESCAPE_PATTERN.matcher(javaRegex);
        while (escapeMatcher.find()) {
            javaRegex = javaRegex.replace(escapeMatcher.group(1), escapeMatcher.group(2));
        }
        final StringBuilder sb = new StringBuilder();
        sb.append(source);
        // regexp_matches needs VARCHAR; DuckDB won't coerce numeric columns (e.g. store_sqft),
        // so cast like PostgreSqlDialect does.
        sb.append(" IS NOT NULL AND regexp_matches(CAST(");
        sb.append(source);
        sb.append(" AS VARCHAR), ");
        // anchored like Pattern.matches (RE2 supports \A and \z)
        quoteStringLiteral(sb, "\\A(?:" + javaRegex + ")\\z");
        if (mappedFlags.length() > 0) {
            sb.append(", ");
            quoteStringLiteral(sb, mappedFlags.toString());
        }
        sb.append(")");
        return Optional.of(sb.toString());
    }

    /** DuckDB has no {@code ALTER INDEX ... RENAME} — verified unsupported. */
    @Override
    public boolean supportsRenameIndex() {
        return false;
    }

    /** DuckDB has no constraint rename — verified unsupported. */
    @Override
    public boolean supportsRenameConstraint() {
        return false;
    }

    /**
     * True — DuckDB supports the ANSI {@code RENAME TO} syntax. It still rejects
     * it at runtime with a "Dependency Error" if the table has a dependent
     * object (e.g. an index); that's a runtime constraint, not a syntax gap, so
     * the flag stays true and callers must handle the failure themselves.
     */
    @Override
    public boolean supportsRenameTable() {
        return true;
    }

    /**
     * True — DuckDB supports the ANSI {@code RENAME COLUMN} syntax. Same runtime
     * caveat as {@link #supportsRenameTable}: rejected with a "Dependency Error"
     * when the column has a dependent index, not because the syntax is
     * unsupported.
     */
    @Override
    public boolean supportsRenameColumn() {
        return true;
    }

    /** DuckDB supports {@code GROUPING SETS}, {@code ROLLUP} and {@code CUBE}. */
    @Override
    public boolean supportsGroupingSets() {
        return true;
    }

    /** DuckDB supports {@code ORDER BY ... NULLS FIRST/LAST} natively. */
    @Override
    protected boolean supportsNullsOrdering() {
        return true;
    }

    @Override
    public StringBuilder generateOrderByNulls(CharSequence expr, boolean ascending, boolean collateNullsLast) {
        return generateOrderByNullsAnsi(expr, ascending, collateNullsLast);
    }

    /**
     * DuckDB: {@code LIMIT n OFFSET m} (Postgres form) — both clauses optional.
     * The inherited ANSI {@code OFFSET ... ROWS FETCH NEXT ... ROWS ONLY} form
     * is not assumed to be supported.
     */
    @Override
    public PaginationGenerator paginationGenerator() {
        var local = cachedPaginationGenerator;
        if (local != null)
            return local;
        local = new PaginationGenerator() {
            @Override
            public String paginate(OptionalLong limit, OptionalLong offset) {
                StringBuilder sb = new StringBuilder();
                limit.ifPresent(l -> {
                    if (l < 0)
                        throw new IllegalArgumentException("limit must be >= 0");
                    sb.append(" LIMIT ").append(l);
                });
                offset.ifPresent(o -> {
                    if (o < 0)
                        throw new IllegalArgumentException("offset must be >= 0");
                    sb.append(" OFFSET ").append(o);
                });
                return sb.toString();
            }

            @Override
            public PreparedPaging paginatePrepared(boolean withLimit, boolean withOffset) {
                if (withLimit && withOffset) {
                    return new PreparedPaging(
                        "LIMIT ? OFFSET ?",
                        List.of(PagingParam.LIMIT, PagingParam.OFFSET)
                    );
                } else if (withLimit) {
                    return new PreparedPaging(
                        "LIMIT ?",
                        List.of(PagingParam.LIMIT)
                    );
                } else if (withOffset) {
                    return new PreparedPaging(
                        "OFFSET ?",
                        List.of(PagingParam.OFFSET)
                    );
                } else {
                    return new PreparedPaging("", List.of());
                }
            }
        };
        cachedPaginationGenerator = local;
        return local;
    }


    private static String charLiteral(char c) {
        return c == '\'' ? "''''" : "'" + c + "'";
    }

    /**
     * Upsert via {@code INSERT ... ON CONFLICT (keys) DO NOTHING | DO UPDATE SET c = EXCLUDED.c}
     * — the PostgreSQL form, which DuckDB implements. It needs a PRIMARY KEY or
     * UNIQUE constraint over the key columns.
     */
    @Override
    public MergeGenerator mergeGenerator() {
        var local = cachedMergeGenerator;
        if (local != null) {
            return local;
        }
        local = new MergeGenerator() {
            @Override
            public boolean supportsMerge() {
                return true;
            }

            @Override
            public Optional<String> upsert(UpsertSpec spec, List<String> values) {
                MergeGenerator.requireValuesMatch(spec, values);
                StringBuilder sb = new StringBuilder("INSERT INTO ").append(qualified(spec.target())).append(" (");
                appendQuotedCsv(sb, spec.insertColumns());
                sb.append(") VALUES (").append(String.join(", ", values)).append(")");
                appendConflict(sb, spec);
                return Optional.of(sb.toString());
            }

            @Override
            public Optional<String> upsertSelect(UpsertSpec spec, String select) {
                StringBuilder sb = new StringBuilder("INSERT INTO ").append(qualified(spec.target())).append(" (");
                appendQuotedCsv(sb, spec.insertColumns());
                sb.append(") ").append(select);
                appendConflict(sb, spec);
                return Optional.of(sb.toString());
            }

            private void appendConflict(StringBuilder sb, UpsertSpec spec) {
                sb.append(" ON CONFLICT (");
                appendQuotedCsv(sb, spec.keyColumns());
                sb.append(") ");
                if (spec.updateColumns().isEmpty()) {
                    sb.append("DO NOTHING");
                    return;
                }
                sb.append("DO UPDATE SET ");
                for (int i = 0; i < spec.updateColumns().size(); i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    String c = quoteIdentifier(spec.updateColumns().get(i)).toString();
                    sb.append(c).append(" = EXCLUDED.").append(c);
                }
            }
        };
        cachedMergeGenerator = local;
        return local;
    }

    /** {@code ATTACH 'path' AS alias (READ_ONLY)} and {@code DETACH alias}. */
    @Override
    public AttachGenerator attachGenerator() {
        return new AttachGenerator() {
            @Override
            public boolean supportsAttach() {
                return true;
            }

            @Override
            public Optional<String> attach(String alias, String location, boolean readOnly) {
                return Optional.of("ATTACH '" + location.replace("'", "''") + "' AS "
                        + quoteIdentifier(alias) + (readOnly ? " (READ_ONLY)" : ""));
            }

            @Override
            public Optional<String> detach(String alias) {
                return Optional.of("DETACH " + quoteIdentifier(alias));
            }
        };
    }

    /**
     * A transaction sees the database as of its first statement; a moment cannot be handed to another connection.
     * Reads of one moment run one after the other, each on all cores.
     */
    @Override
    public ConsistentReadGenerator consistentReadGenerator() {
        return new ConsistentReadGenerator() {

            @Override
            public Sharing sharing() {
                return Sharing.ONE_CONNECTION;
            }

            @Override
            public Optional<String> momentQuery() {
                return Optional.of("SELECT txid_current()");
            }
        };
    }

    /** No storage ranges; the estimate comes from {@code duckdb_tables()}, without a byte size. */
    @Override
    public TableStatisticsGenerator tableStatisticsGenerator() {
        return new TableStatisticsGenerator() {

            @Override
            public Optional<String> estimateQuery(TableReference table) {
                StringBuilder sb = new StringBuilder("SELECT estimated_size, -1 FROM duckdb_tables() WHERE table_name = ");
                quoteStringLiteral(sb, table.name());
                table.schema().ifPresent(schema -> {
                    sb.append(" AND schema_name = ");
                    quoteStringLiteral(sb, schema.name());
                });
                return Optional.of(sb.append(" LIMIT 1").toString());
            }

            /** File databases are named after the file, in-memory ones {@code memory}. */
            @Override
            public Optional<String> catalogName(String location) {
                if (location == null || location.isBlank() || location.startsWith(":memory:")) {
                    return Optional.of("memory");
                }
                String file = Path.of(location).getFileName().toString();
                int dot = file.lastIndexOf('.');
                return Optional.of(dot > 0 ? file.substring(0, dot) : file);
            }

            /** {@code SET search_path = 'catalog.schema,...'} — two-part names then resolve by schema. */
            @Override
            public List<String> resolveSchemas(Map<String, List<String>> catalogs) {
                String path = catalogs.entrySet().stream()
                        .flatMap(e -> e.getValue().stream().map(schema -> e.getKey() + "." + schema))
                        .map(entry -> entry.replace("'", "''"))
                        .collect(Collectors.joining(","));
                return List.of("SET search_path = '" + path + "'");
            }

            @Override
            public List<String> restoreSchemas() {
                return List.of("RESET search_path");
            }
        };
    }

    /**
     * Bulk load via {@code read_csv}. Uses {@code header=false} with {@code skip}
     * because {@code header=true} would take the type line as the first data row
     * and turn every column into VARCHAR.
     */
    @Override
    public BulkLoadGenerator bulkLoadGenerator() {
        return new BulkLoadGenerator() {

            @Override
            public boolean supportsBulkLoad() {
                return true;
            }

            /**
             * {@code read_csv(path, header=false, skip=n, delim, quote, names=[...], all_varchar=true)}:
             * every value as VARCHAR, so the INSERT casts into the target types.
             */
            @Override
            public Optional<String> delimitedFileRelation(Path csvFile,
                    List<String> columns, char delimiter, char quote, int skipLines) {
                String file = csvFile.toAbsolutePath().toString().replace("'", "''");
                String names = columns.stream().map(c -> "'" + c.replace("'", "''") + "'")
                        .collect(Collectors.joining(", "));
                return Optional.of("read_csv('" + file + "', header=false, skip=" + skipLines
                        + ", delim=" + charLiteral(delimiter) + ", quote=" + (quote == 0 ? "''" : charLiteral(quote))
                        + ", names=[" + names + "], all_varchar=true)");
            }

            @Override
            public Optional<String> loadFromDelimitedFile(
                    TableReference target, List<String> columns,
                    Path csvFile, char delimiter, int skipLines, String nullLiteral) {
                String quotedColumns = columns.stream().map(DuckDbDialect.this::quoteIdentifier)
                        .collect(Collectors.joining(", "));
                String file = csvFile.toAbsolutePath().toString().replace("'", "''");
                return Optional.of("INSERT INTO " + qualified(target) + " (" + quotedColumns
                        + ") SELECT * FROM read_csv('" + file + "', header=false, skip=" + skipLines + ", delim='"
                        + (delimiter == '\'' ? "''" : String.valueOf(delimiter)) + "', nullstr='"
                        + nullLiteral.replace("'", "''") + "')");
            }
        };
    }

    /**
     * {@code STRING_AGG([DISTINCT] operand, 'separator' ORDER BY ...)}; without a separator DuckDB joins with a comma.
     * A DISTINCT aggregate may only be ordered by its own argument ("ORDER BY expressions must appear in the argument
     * list"): DISTINCT is kept where every order column is the operand, and left out where the list is ordered by
     * another column. A quote in the separator is doubled.
     */
    @Override
    public Optional<String> generateListAgg(CharSequence operand, boolean distinct, String separator,
            String coalesce, String onOverflowTruncate, List<OrderedColumn> columns) {
        boolean ordered = columns != null && !columns.isEmpty();
        StringBuilder buf = new StringBuilder(64);
        buf.append("STRING_AGG(");
        if (distinct && (!ordered || ordersByOperandOnly(operand, columns))) {
            buf.append("DISTINCT ");
        }
        buf.append(operand);
        if (separator != null) {
            buf.append(", '").append(separator.replace("'", "''")).append("'");
        }
        if (ordered) {
            buf.append(" ORDER BY ").append(buildOrderedColumnsClause(columns));
        }
        buf.append(")");
        return Optional.of(buf.toString());
    }

    /** Whether every order column is the operand, as a name, a quoted name or a quoted name of its table. */
    private boolean ordersByOperandOnly(CharSequence operand, List<OrderedColumn> columns) {
        String op = operand.toString().trim();
        return columns.stream()
                .allMatch(c -> op.equals(c.columnName()) || op.equals(quoteIdentifier(c.columnName()))
                        || (c.tableName() != null && op.equals(quoteIdentifier(c.tableName(), c.columnName()))));
    }


    @Override
    public Optional<String> generateBitAggregation(BitOperation operation, CharSequence operand) {
        StringBuilder buf = new StringBuilder(64);
        StringBuilder result = switch (operation) {
        case AND -> buf.append("bit_and(").append(operand).append(")");
        case OR -> buf.append("bit_or(").append(operand).append(")");
        case XOR -> buf.append("bit_xor(").append(operand).append(")");
        case NAND -> buf.append("~(bit_and(").append(operand).append("))");
        case NOR -> buf.append("~(bit_or(").append(operand).append("))");
        case NXOR -> buf.append("~(bit_xor(").append(operand).append("))");
        };
        return Optional.of(result.toString());
    }

    @Override
    public boolean supportsBitAggregation(BitOperation operation) {
        return true; // DucDb supports all bit operations
    }

    /**
     * {@code PERCENTILE_DISC(p) WITHIN GROUP (ORDER BY col [DESC])}, the standard form, which DuckDB reads; its own
     * {@code quantile_disc(col, p)} takes no order, so a descending percentile came out ascending.
     */
    @Override
    public Optional<String> generatePercentileDisc(double percentile, boolean desc, String tableName,
            String columnName) {
        return Optional
                .of(buildPercentileFunction("PERCENTILE_DISC", percentile, desc, tableName, columnName).toString());
    }

    /** {@code PERCENTILE_CONT(p) WITHIN GROUP (ORDER BY col [DESC])}, as {@link #generatePercentileDisc}. */
    @Override
    public Optional<String> generatePercentileCont(double percentile, boolean desc, String tableName,
            String columnName) {
        return Optional
                .of(buildPercentileFunction("PERCENTILE_CONT", percentile, desc, tableName, columnName).toString());
    }

    /** The n-th value of the group's rows in their order: an ordered list, its n-th element (V-82). */
    @Override
    public Optional<String> generateNthValueAgg(CharSequence operand, boolean ignoreNulls, Integer n,
            List<OrderedColumn> columns) {
        return Optional.of(buildNthValueOfArray("list", operand, ignoreNulls, columns, "list_extract(",
                ", " + AggregationGenerator.nthIndex(n) + ")").toString());
    }

    /**
     * No.
     *
     * <p>
     * DuckDB, like SQLite, is single-writer: concurrent {@code CREATE TABLE}
     * transactions from separate connections against the same database
     * conflict on the shared catalog ("Catalog write-write conflict") instead
     * of dividing the work.
     */
    @Override
    public boolean supportsParallelLoading() {
        return false;
    }

    @Override
    public boolean supportsPercentileDisc() {
        return true;
    }

    @Override
    public boolean supportsPercentileCont() {
        return true;
    }

    @Override
    public boolean supportsNthValue() {
        return true;
    }

    /** The NULL values are left out of the list with {@code FILTER (WHERE v IS NOT NULL)}. */
    @Override
    public boolean supportsNthValueIgnoreNulls() {
        return true;
    }

    @Override
    public boolean supportsListAgg() {
        return true;
    }

    @Override
    public StringBuilder generateKnownFunction(KnownFunction function,
            List<? extends CharSequence> arguments) {
        return switch (function) {
        case MONTH_NAME -> {
            if (arguments.size() != 1) {
                throw new IllegalArgumentException("MONTH_NAME expects 1 argument(s), got " + arguments.size());
            }
            // monthname gives the English name whatever the locale
            yield new StringBuilder("monthname(").append(arguments.get(0)).append(")");
        }
        case TO_TEXT -> {
            if (arguments.size() != 1) {
                throw new IllegalArgumentException("TO_TEXT expects 1 argument(s), got " + arguments.size());
            }
            // DuckDB's VARCHAR has no length
            yield new StringBuilder("CAST(").append(arguments.get(0)).append(" AS VARCHAR)");
        }
        case DATE_FROM_PARTS -> {
            if (arguments.size() != 3) {
                throw new IllegalArgumentException("DATE_FROM_PARTS expects 3 argument(s), got " + arguments.size());
            }
            yield new StringBuilder("make_date(").append(arguments.get(0)).append(", ").append(arguments.get(1))
                    .append(", ").append(arguments.get(2)).append(")");
        }
        default -> super.generateKnownFunction(function, arguments);
        };
    }

    /** DuckDB has no roles. */
    @Override
    public boolean supportsRoles() {
        return false;
    }
}

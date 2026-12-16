/*
 * Copyright (c) 2024 Contributors to the Eclipse Foundation.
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

package org.eclipse.daanse.sql.guard.jsqltranspiler;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import org.eclipse.daanse.sql.dialect.api.Dialect;
import org.eclipse.daanse.sql.deparser.api.DialectDeparser;
import org.eclipse.daanse.sql.guard.api.SqlGuard;
import org.eclipse.daanse.sql.guard.api.elements.DatabaseCatalog;
import org.eclipse.daanse.sql.guard.api.elements.DatabaseSchema;
import org.eclipse.daanse.sql.guard.api.elements.DatabaseTable;
import org.eclipse.daanse.sql.guard.api.exception.EmptyStatementGuardException;
import org.eclipse.daanse.sql.guard.api.exception.GuardException;
import org.eclipse.daanse.sql.guard.api.exception.UnallowedStatementTypeGuardException;
import org.eclipse.daanse.sql.guard.api.exception.UnparsableStatementGuardException;
import org.eclipse.daanse.sql.guard.api.exception.UnresolvableObjectsGuardException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import ai.starlake.transpiler.CatalogNotFoundException;
import ai.starlake.transpiler.ColumnNotFoundException;
import ai.starlake.transpiler.JSQLResolver;
import ai.starlake.transpiler.SchemaNotFoundException;
import ai.starlake.transpiler.TableNotDeclaredException;
import ai.starlake.transpiler.TableNotFoundException;
import ai.starlake.transpiler.schema.JdbcColumn;
import ai.starlake.transpiler.schema.JdbcMetaData;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.StatementFeatures;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.StmtFeature;
import net.sf.jsqlparser.statement.select.Select;

public class TranspilerSqlGuard implements SqlGuard {

    private static final String DELETE_IS_NOT_PERMITTED = "DELETE is not permitted.";
    private static final String UPDATE_IS_NOT_PERMITTED = "UPDATE is not permitted.";
    private static final String INSERT_IS_NOT_PERMITTED = "INSERT is not permitted.";
    private static final String NOTHING_WAS_SELECTED = "Nothing was selected.";
    private static final String QUERY_HAS_DISAllOWED_FUNCTIONS = "Query has disallowed functions.";
    private static final String COULD_NOT_VALIDATE = "Statement could not be validated.";
    private static final String ONLY_ONE_STATEMENT_IS_PERMITTED = "Only a single statement is permitted.";
    private static final String STATEMENT_HAS_SIDE_EFFECTS = "Statement has side effects or does not return rows.";
    private static final String STATEMENT_TOO_LONG = "Statement is too long.";
    private static final String STATEMENT_TOO_DEEP = "Statement is nested too deeply.";

    /** The longest statement text the guard reads, in characters. */
    static final int MAX_STATEMENT_LENGTH = 100_000;
    /** How much of a statement, or of a message that quotes one, the log shows, in characters. */
    static final int LOGGED_LENGTH = 300;
    private static final Logger LOGGER = LoggerFactory.getLogger(TranspilerSqlGuard.class);
    private JdbcMetaData jdbcMetaDataToCopy;
    private CanonicalNames canonicalNames;
    private List<String> whitelistFunctionsPatterns = new ArrayList<>();
    private Dialect dialect;
    private DialectDeparser dialectDeparser;

    public TranspilerSqlGuard(String currentCatalogName, String currentSchemaName, DatabaseCatalog databaseCatalog, List<String> whitelistFunctionsPatterns, Dialect dialect, DialectDeparser dialectDeparser) {
        this.whitelistFunctionsPatterns = whitelistFunctionsPatterns;
        this.dialectDeparser = dialectDeparser;
        jdbcMetaDataToCopy = calculateMetaData(currentCatalogName, currentSchemaName, databaseCatalog);
        canonicalNames = new CanonicalNames(currentSchemaName, databaseCatalog, dialect.caseFolding());
        this.dialect = dialect;

    }

    @Override
    public String guard(String sqlStr) throws GuardException {

        if (sqlStr == null || sqlStr.trim().isEmpty()) {
            LOGGER.atInfo().log("guard incoming: an empty statement, refused");
            throw new EmptyStatementGuardException();
        }
        if (sqlStr.length() > MAX_STATEMENT_LENGTH) {
            // refused unread: the log learns how long it was, nothing of what it says
            LOGGER.atInfo().log("guard incoming: {} characters, refused: {}", sqlStr.length(), STATEMENT_TOO_LONG);
            throw new GuardException(STATEMENT_TOO_LONG);
        }

        LOGGER.atInfo().addArgument(() -> loggable(sqlStr)).log("guard incoming: {}");

        // the resolvers write derived tables into the meta data they are given: each
        // statement gets its own copy, so that no statement changes what the next may read
        JSQLResolver resolver = new JSQLResolver(JdbcMetaData.copyOf(jdbcMetaDataToCopy));

        try {
            // parse the whole input as a script: CCJSqlParserUtil.parse() stops after the
            // first statement and would silently drop a trailing "; DROP TABLE ..." (or
            // any other statement) from what is validated and rewritten.
            Statements statements = CCJSqlParserUtil.parseStatements(BlankLines.collapse(sqlStr));
            if (statements == null || statements.isEmpty()) {
                // e.g. a comment-only input parses to an empty script
                throw new EmptyStatementGuardException();
            }
            if (statements.size() > 1) {
                throw new UnallowedStatementTypeGuardException(ONLY_ONE_STATEMENT_IS_PERMITTED);
            }
            Statement st = statements.get(0);

            // we can test for SELECT, though in practise it won't protect us from harmful statements
            if (st instanceof Select) {

                // A statement can parse as a Select yet still carry a data-modifying
                // statement wrapped in a WITH item (e.g. WITH x AS (UPDATE ...) SELECT ...).
                // The resolver does not populate its update/insert column lists for that
                // case, so reject it explicitly before anything else.
                validateReadOnly((Select) st);

                // what the statement may contain, by the kind of each node; reads every
                // string literal once so that the dialect writes it again
                List<String> policyDisallowed = StatementPolicy.check(st, this::isWhitelistedFunction);

                // each OVER w gets the definition of w: its expressions are resolved, checked
                // and written where they are used
                WrittenNames.inlineWindows(st);

                // before any resolver adds columns of its own (it expands every *)
                Set<Column> writtenColumns = DeparserColumResolver.columnsOf(st);

                // ORDER BY an output alias: the resolver does not know output aliases
                OutputAliasOrdering aliasOrdering = OutputAliasOrdering.detach((Select) st, dialect.caseFolding());

                resolver.resolve(st);

                // select columns should not be empty
                final List<JdbcColumn> selectColumns = resolver.getSelectColumns();
                if (selectColumns.isEmpty()) {
                    LOGGER.atInfo().log(NOTHING_WAS_SELECTED);
                    throw new GuardException(NOTHING_WAS_SELECTED);
                }

                // any delete columns must be empty
                final List<JdbcColumn> deleteColumns = resolver.getDeleteColumns();
                if (!deleteColumns.isEmpty()) {
                    LOGGER.atInfo().log(DELETE_IS_NOT_PERMITTED);
                    throw new GuardException(DELETE_IS_NOT_PERMITTED);
                }

                // any update columns must be empty
                final List<JdbcColumn> updateColumns = resolver.getUpdateColumns();
                if (!updateColumns.isEmpty()) {
                    LOGGER.atInfo().log(UPDATE_IS_NOT_PERMITTED);
                    throw new GuardException(UPDATE_IS_NOT_PERMITTED);
                }

                // any insert columns must be empty
                final List<JdbcColumn> insertColumns = resolver.getInsertColumns();
                if (!insertColumns.isEmpty()) {
                    LOGGER.atInfo().log(INSERT_IS_NOT_PERMITTED);
                    throw new GuardException(INSERT_IS_NOT_PERMITTED);
                }

                // check functions
                final List<Expression> functions = resolver.getFunctions();
                final Set<String> functionNames = resolver.getFlatFunctionNames();

                List<String> allowedFunctions = new ArrayList<>();
                List<String> disallowedFunctions = new ArrayList<>();

                for (String function : functionNames) {
                    if (isWhitelistedFunction(function)) {
                        allowedFunctions.add(function);
                    } else {
                        disallowedFunctions.add(function);
                    }
                }
                disallowedFunctions.addAll(policyDisallowed);
                if (!disallowedFunctions.isEmpty()) {
                    LOGGER.atInfo().log(QUERY_HAS_DISAllOWED_FUNCTIONS);
                    throw new GuardException(QUERY_HAS_DISAllOWED_FUNCTIONS);
                }

                // Second net: JSqlParser's own statement classification (since 5.4). It
                // covers side effects this guard does not model explicitly (session or
                // transaction changes, opaque calls, statement types added upstream).
                // Functions the resolver saw were already proven against the whitelist
                // above, so this can only reject for reasons the checks before did not see.
                validateFeatures(st, allowedFunctions);

                // we can finally resolve for the actually returned columns
                // on the very same AST that was validated above: no second parse
                DeparserColumResolver columResolver = new DeparserColumResolver(
                        JdbcMetaData.copyOf(jdbcMetaDataToCopy), dialect, dialectDeparser, canonicalNames);
                columResolver.setCommentFlag(false);
                columResolver.setErrorMode(JdbcMetaData.ErrorMode.STRICT);
                columResolver.setWrittenColumns(writtenColumns);

                String rewritten = columResolver.getResolvedStatementText(st, aliasOrdering::restore);

                // the text, read again as the database reads it, must hold what was checked
                WrittenStatementCheck.check(rewritten, st, dialect);

                LOGGER.atInfo().addArgument(() -> loggable(rewritten)).log("guard outgoing: {}");

                return rewritten;

            } else {
                throw new UnallowedStatementTypeGuardException(
                    st.getClass().getSimpleName().toUpperCase() + " is not permitted.");
            }
        } catch (JSQLParserException ex) {
            throw new UnparsableStatementGuardException();
        } catch (CatalogNotFoundException | ColumnNotFoundException | SchemaNotFoundException
            | TableNotDeclaredException | TableNotFoundException ex) {
            throw new UnresolvableObjectsGuardException(ex.getMessage());
        } catch (StatementPolicy.DisallowedFunctionException ex) {
            LOGGER.atInfo().addArgument(QUERY_HAS_DISAllOWED_FUNCTIONS).addArgument(() -> loggable(ex.name))
                    .log("{}: {}");
            throw new GuardException(QUERY_HAS_DISAllOWED_FUNCTIONS);
        } catch (StatementPolicy.RefusedException | AstWalk.UnreadableNodeException ex) {
            LOGGER.atInfo().addArgument(() -> loggable(ex.getMessage())).log("{}");
            throw new GuardException(ex.getMessage());
        } catch (StackOverflowError ex) {
            // a statement nested too deeply for the parser or a resolver: refused, not thrown
            throw new GuardException(STATEMENT_TOO_DEEP);
        } catch (CanonicalNames.NameException ex) {
            LOGGER.atInfo().addArgument(() -> loggable(ex.getMessage())).log("{}");
            throw new UnresolvableObjectsGuardException(ex.getMessage());
        } catch (RuntimeException ex) {
            // Fail closed: any unexpected error while validating untrusted SQL must
            // deny the statement, never let it through or leak an internal exception.
            LOGGER.atWarn().setCause(ex).log(COULD_NOT_VALIDATE);
            throw new GuardException(COULD_NOT_VALIDATE);
        }

    }

    /**
     * A text of the caller as the log shows it: its first {@link #LOGGED_LENGTH} characters and,
     * where it is longer, how long it is. Line breaks, and every other control character but the tab,
     * are written as escapes, so that no text can fill the log or begin a line of its own in it.
     */
    static String loggable(String text) {
        if (text == null) {
            return "null";
        }
        int end = Math.min(text.length(), LOGGED_LENGTH);
        if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        StringBuilder logged = new StringBuilder(end + 32);
        for (int i = 0; i < end; i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                logged.append("\\n");
            } else if (c == '\r') {
                logged.append("\\r");
            } else if (c != '\t' && (Character.isISOControl(c) || c == '\u2028' || c == '\u2029')) {
                logged.append(String.format("\\u%04x", (int) c));
            } else {
                logged.append(c);
            }
        }
        if (end < text.length()) {
            logged.append("... (").append(text.length()).append(" characters)");
        }
        return logged.toString();
    }

    /**
     * Whether a function name, as the resolver reports it, is matched in full by a
     * whitelist pattern.
     *
     * SQL resolves an unquoted function name without regard to case: {@code SUM(x)},
     * {@code Sum(x)} and {@code sum(x)} call the same function. A pattern therefore
     * matches an unquoted name case-insensitively. A quoted name is exact in SQL and
     * may name a different, user-defined function ({@code "SUM"(x)} on PostgreSQL), so
     * it keeps the exact, case-sensitive match. The resolver reports quoted names with
     * their quotes, which is what tells the two apart.
     */
    static boolean isWhitelisted(List<String> patterns, String function) {
        boolean quoted = function.indexOf('"') >= 0 || function.indexOf('`') >= 0 || function.indexOf('[') >= 0;
        for (String pattern : patterns) {
            Pattern compiled = quoted ? Pattern.compile(pattern)
                    : Pattern.compile(pattern, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            if (compiled.matcher(function).matches()) {
                return true;
            }
        }
        return false;
    }

    private boolean isWhitelistedFunction(String function) {
        return isWhitelisted(whitelistFunctionsPatterns, function);
    }

    private void validateFeatures(Statement st, List<String> allowedFunctions) throws GuardException {
        // the feature visitor reports function names lower-cased; the whitelist patterns
        // are case-sensitive, so accept every name the resolver-based check already passed
        StatementFeatures features = st.getFeatures(name -> isWhitelistedFunction(name)
                || allowedFunctions.stream().anyMatch(allowed -> allowed.equalsIgnoreCase(name)));
        boolean sideEffect = features.may(StmtFeature.MODIFIES_DATA)
                || features.may(StmtFeature.MODIFIES_SCHEMA)
                || features.may(StmtFeature.MODIFIES_SESSION)
                || features.may(StmtFeature.MODIFIES_TRANSACTION)
                || features.may(StmtFeature.OPAQUE);
        if (sideEffect || !features.returnsResultSet()) {
            // the features list the references they could not resolve, names taken from the statement
            LOGGER.atInfo().addArgument(STATEMENT_HAS_SIDE_EFFECTS)
                    .addArgument(() -> loggable(String.valueOf(features))).log("{} features: {}");
            throw new GuardException(STATEMENT_HAS_SIDE_EFFECTS);
        }
    }

    private static void validateReadOnly(Select select) throws GuardException {
        Optional<String> violation = new ReadOnlyStatementValidator().firstViolation(select);
        if (violation.isPresent()) {
            String message = violation.get();
            LOGGER.atInfo().log(message);
            if (ReadOnlyStatementValidator.STATEMENT_IS_NOT_PERMITTED.equals(message)) {
                throw new UnallowedStatementTypeGuardException(message);
            }
            throw new GuardException(message);
        }
    }

    private static JdbcMetaData calculateMetaData(String currentCatalogName, String currentSchemaName,
            DatabaseCatalog databaseCatalog) {
        JdbcMetaData jdbcMetaData = new JdbcMetaData(currentCatalogName, currentSchemaName);

        for (DatabaseSchema schema : databaseCatalog.getDatabaseSchemas()) {
            for (DatabaseTable table : schema.getDatabaseTables()) {

                List<JdbcColumn> jdbcColumns = table.getDatabaseColumns().stream()
                        .map(c -> new JdbcColumn(c.getName())).toList();
                jdbcMetaData.addTable(schema.getName(), table.getName(), jdbcColumns);
            }
        }
        return jdbcMetaData;
    }

}

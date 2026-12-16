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
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.eclipse.daanse.sql.dialect.api.Dialect;
import org.eclipse.daanse.sql.dialect.api.IdentifierCaseFolding;
import org.eclipse.daanse.sql.deparser.api.DialectDeparser;
import org.eclipse.daanse.sql.guard.jsqltranspiler.CanonicalNames.TableEntry;

import ai.starlake.transpiler.JSQLColumResolver;
import ai.starlake.transpiler.schema.JdbcMetaData;
import ai.starlake.transpiler.schema.JdbcResultSetMetaData;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.Alias;
import net.sf.jsqlparser.expression.WindowDefinition;
import net.sf.jsqlparser.expression.WindowElement;
import net.sf.jsqlparser.expression.WindowOffset;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.Limit;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.ParenthesedFromItem;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SelectVisitor;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.Values;
import net.sf.jsqlparser.statement.select.WithItem;
import net.sf.jsqlparser.util.TablesNamesFinder;

public class DeparserColumResolver extends JSQLColumResolver {

    final JdbcMetaData metaData;
    private final Dialect dialect;
    private final DialectDeparser dialectDeparser;
    private final CanonicalNames names;
    private Set<Column> writtenColumns;

    public DeparserColumResolver(JdbcMetaData metaData, Dialect dialect, DialectDeparser dialectDeparser) {
        this(metaData, dialect, dialectDeparser, null);
    }

    DeparserColumResolver(JdbcMetaData metaData, Dialect dialect, DialectDeparser dialectDeparser,
            CanonicalNames names) {
        super(metaData);
        this.metaData = metaData;
        this.dialect = dialect;
        this.dialectDeparser = dialectDeparser;
        this.names = names;
    }

    /**
     * Parses the text as a script and resolves its one statement; a text of more than one statement is refused by
     * name, as the guard refuses it. {@code CCJSqlParserUtil.parse} stopped after the first statement before JSqlParser
     * 5.4.162 and resolved "SELECT ...; DROP ..." as if the rest were not there; it refuses the rest now, but only with
     * a parser message.
     */
    @Override
    public String getResolvedStatementText(String sqlStr) throws JSQLParserException {
        Statements statements =
                CCJSqlParserUtil.parseStatements(BlankLines.collapse(sqlStr));
        if (statements == null || statements.size() != 1) {
            throw new JSQLParserException("expected exactly one statement, the text holds "
                    + (statements == null ? 0 : statements.size()));
        }
        return getResolvedStatementText(statements.get(0));
    }

    /**
     * The columns the query itself wrote, collected before any resolver ran. A column of
     * a select list that is not among them was expanded from a {@code *} by the resolver.
     */
    void setWrittenColumns(Set<Column> writtenColumns) {
        this.writtenColumns = writtenColumns;
    }

    /** Every column of a statement, by identity. */
    static Set<Column> columnsOf(Statement st) {
        Set<Column> columns = Collections.newSetFromMap(new IdentityHashMap<>());
        new TablesNamesFinder<Void>() {
            @Override
            public <S> Void visit(Column column, S context) {
                columns.add(column);
                return super.visit(column, context);
            }
        }.getTables(st);
        return columns;
    }

    /**
     * Resolves and deparses an already parsed statement, so a caller that has the AST
     * in hand (the guard, which validated it first) does not pay for a second parse.
     */
    public String getResolvedStatementText(Statement st) {
        return getResolvedStatementText(st, () -> {
        });
    }

    /**
     * As {@link #getResolvedStatementText(Statement)}; {@code afterResolve} runs between
     * resolving and writing, to put back what was held out of the resolver.
     */
    String getResolvedStatementText(Statement st, Runnable afterResolve) {
        if (st instanceof Select) {
            Select select = (Select) st;
            // the resolver qualifies every table, CTE references included; remember
            // which ones the query wrote without a schema
            Set<Table> writtenUnqualified = Collections.newSetFromMap(new IdentityHashMap<>());
            new TablesNamesFinder<Void>() {
                @Override
                public <S> Void visit(Table table, S context) {
                    if (table.getSchemaName() == null) {
                        writtenUnqualified.add(table);
                    }
                    return super.visit(table, context);
                }
            }.getTables((Statement) select);
            select.accept((SelectVisitor<JdbcResultSetMetaData>) this, JdbcMetaData.copyOf(metaData));
            afterResolve.run();
            new Canonicaliser(writtenUnqualified).statement(select);
        }

        // the statement's own names, written so that every database reads each as one name
        WrittenNames.normalize(st, dialect);
        return dialectDeparser.deparse(st, dialect);
    }

    /**
     * Writes every catalog object with the name the database gives it, whatever spelling
     * the query used, and trims the qualifiers the connection already implies.
     *
     * The resolver library matches names case-insensitively but keeps the query's
     * spelling, and fills in qualifiers without ever replacing them; the deparser quotes
     * what the tree holds. This pass walks the statement one SELECT at a time. The FROM
     * items of a SELECT are its sources: a catalog table gets its real schema and name, a
     * derived table or CTE offers the columns its query returns. A column is then written
     * through the source it belongs to, looked up in the SELECT's own sources first and
     * then in the enclosing ones, as SQL scopes it. Aliases keep the query's spelling.
     * Names are stored unquoted; the deparser quotes them with the dialect's own quote
     * character. Column references keep just the table name or alias: the FROM item
     * carries the schema, and the connection is scoped to the current catalog.
     *
     * With a catalog (the guard) the pass is also the guard's own check, independent of
     * the resolver library, which does not look at every clause: it walks every clause of
     * every SELECT and refuses a table that is neither a catalog table nor a CTE in scope,
     * a column no source in scope offers, and a part it cannot check. A table written with
     * a schema is never a CTE. A column found in an enclosing SELECT is written with that
     * SELECT's table, so the database cannot take it for a column of an inner table the
     * catalog does not show.
     */
    private final class Canonicaliser {

        /**
         * A FROM item: the name it is referred by, the columns it offers, for a CTE the
         * name its references are written with, and the qualifier a column the guard
         * writes for it takes (the alias, or the CTE's name; none for a catalog table,
         * which is written with its schema and name).
         */
        private record Source(String key, TableEntry table, boolean aliased, Map<String, List<String>> columns,
                String reference, String qualifier) {
        }

        private static final class Scope {
            final Scope parent;
            final List<Source> sources = new ArrayList<>();
            final Map<String, Source> ctes = new LinkedHashMap<>();
            final Map<String, String> outputAliases = new LinkedHashMap<>();
            /** The columns a set operation returns, which its ORDER BY may name; else null. */
            List<String> outputColumns;

            Scope(Scope parent) {
                this.parent = parent;
            }
        }

        private final Set<Table> writtenUnqualified;
        /** Columns the resolver expanded from a *: their qualifiers are its own, not the query's. */
        private final Set<Column> expanded = Collections.newSetFromMap(new IdentityHashMap<>());
        /** The tables and columns checked against the catalog, by identity. */
        private final Set<Object> checked = Collections.newSetFromMap(new IdentityHashMap<>());
        /** With a catalog, anything that cannot be shown to be in it is refused. */
        private final boolean strict = names != null;
        private final IdentifierCaseFolding folding = dialect.caseFolding();
        private final String currentCatalogName = metaData.getCurrentCatalogName();
        private final String currentSchemaName = metaData.getCurrentSchemaName();

        Canonicaliser(Set<Table> writtenUnqualified) {
            this.writtenUnqualified = writtenUnqualified;
        }

        /** Canonicalises the whole statement and, with a catalog, checks that nothing escaped. */
        void statement(Select select) {
            select(select, null);
            if (strict) {
                List<Object> unchecked = UncheckedParts.of(select, checked);
                if (!unchecked.isEmpty()) {
                    throw new CanonicalNames.UncheckedPartException(unchecked.get(0).toString());
                }
            }
        }

        /** Canonicalises a query; returns the names of the columns it returns. */
        List<String> select(Select select, Scope outer) {
            Scope scope = outer;
            if (select.getWithItemsList() != null && !select.getWithItemsList().isEmpty()) {
                scope = new Scope(outer);
                for (WithItem<?> item : select.getWithItemsList()) {
                    if (item.getSelect() == null) {
                        if (strict) {
                            throw new CanonicalNames.UncheckedPartException("WITH " + item);
                        }
                        continue;
                    }
                    if (item.isRecursive() && item.getSelect().getSelect() instanceof SetOperationList body
                            && item.getAlias() != null) {
                        // the recursive branches read the CTE itself: it offers its anchor's columns
                        cte(scope, item, select(body.getSelect(0), scope));
                    }
                    cte(scope, item, select(item.getSelect(), scope));
                }
            }
            if (select instanceof PlainSelect plain) {
                return plain(plain, scope);
            }
            List<String> columns;
            if (select instanceof SetOperationList setOperation) {
                columns = null;
                for (Select branch : setOperation.getSelects()) {
                    List<String> branchColumns = select(branch, scope);
                    if (columns == null) {
                        columns = branchColumns;
                    }
                }
                columns = columns == null ? List.of() : columns;
            } else if (select instanceof ParenthesedSelect parenthesed && parenthesed.getSelect() != null) {
                columns = select(parenthesed.getSelect(), scope);
            } else if (select instanceof Values values) {
                new ColumnWriter(new Scope(scope)).expression(values.getExpressions());
                columns = List.of();
            } else {
                if (strict) {
                    throw new CanonicalNames.UncheckedPartException(select.getClass().getSimpleName());
                }
                return List.of();
            }
            tail(select, scope, columns);
            return columns;
        }

        private void cte(Scope scope, WithItem<?> item, List<String> columns) {
            if (item.getWithItemList() != null && !item.getWithItemList().isEmpty()) {
                columns = new ArrayList<>();
                for (SelectItem<?> column : item.getWithItemList()) {
                    // a name the CTE gives its column, not a reference to one
                    checked.add(column.getExpression());
                    columns.add(referenceTo(column.getExpression().toString()));
                }
            }
            if (item.getAlias() != null && item.getAlias().getName() != null) {
                String key = CanonicalNames.lower(CanonicalNames.bare(item.getAlias().getName()));
                String reference = referenceTo(item.getAlias().getName());
                scope.ctes.put(key, new Source(key, null, true, index(columns), reference, reference));
            }
        }

        /**
         * ORDER BY, LIMIT, OFFSET and FETCH behind a set operation or a parenthesed
         * query: they see the columns it returns, and nothing of its branches.
         */
        private void tail(Select select, Scope outer, List<String> outputColumns) {
            Scope scope = new Scope(outer);
            scope.outputColumns = outputColumns;
            ColumnWriter writer = new ColumnWriter(scope);
            if (select.getOrderByElements() != null) {
                writer.orderBy = true;
                for (OrderByElement element : select.getOrderByElements()) {
                    writer.expression(element.getExpression());
                }
                writer.orderBy = false;
            }
            limits(select, writer);
        }

        private void limits(Select select, ColumnWriter writer) {
            for (Limit limit : new Limit[] { select.getLimit(), select.getLimitBy() }) {
                if (limit != null) {
                    writer.expression(limit.getRowCount());
                    writer.expression(limit.getOffset());
                    writer.expression(limit.getByExpressions());
                }
            }
            if (select.getOffset() != null) {
                writer.expression(select.getOffset().getOffset());
            }
            if (select.getFetch() != null) {
                writer.expression(select.getFetch().getExpression());
            }
        }

        private List<String> plain(PlainSelect select, Scope outer) {
            Scope scope = new Scope(outer);
            List<Join> joins = new ArrayList<>();
            fromItem(select.getFromItem(), scope, outer, joins);
            if (select.getJoins() != null) {
                for (Join join : select.getJoins()) {
                    fromItem(join.getFromItem(), scope, outer, joins);
                    joins.add(join);
                }
            }
            List<String> columns = new ArrayList<>();
            for (SelectItem<?> item : select.getSelectItems()) {
                if (item.getAlias() != null && item.getAlias().getName() != null) {
                    scope.outputAliases.put(CanonicalNames.lower(CanonicalNames.bare(item.getAlias().getName())),
                            item.getAlias().getName());
                }
            }
            if (strict) {
                select.setSelectItems(expandStars(select.getSelectItems(), scope));
            }
            ColumnWriter writer = new ColumnWriter(scope);
            for (SelectItem<?> item : select.getSelectItems()) {
                if (writtenColumns != null && item.getExpression() instanceof Column column
                        && !writtenColumns.contains(column)) {
                    expanded.add(column);
                }
                writer.expression(item.getExpression());
                if (item.getAlias() != null && item.getAlias().getName() != null) {
                    columns.add(referenceTo(item.getAlias().getName()));
                } else if (item.getExpression() instanceof Column column) {
                    columns.add(column.getColumnName());
                }
            }
            for (Join join : joins) {
                if (join.getOnExpressions() != null) {
                    join.getOnExpressions().forEach(writer::expression);
                }
                if (join.getUsingColumns() != null) {
                    join.getUsingColumns().forEach(writer::expression);
                }
            }
            writer.expression(select.getPreWhere());
            writer.expression(select.getWhere());
            writer.expression(select.getOracleHierarchical());
            if (select.getGroupBy() != null) {
                writer.expression(select.getGroupBy().getGroupByExpressionList());
                if (select.getGroupBy().getGroupingSets() != null) {
                    select.getGroupBy().getGroupingSets().forEach(writer::expression);
                }
            }
            writer.expression(select.getHaving());
            writer.expression(select.getQualify());
            if (select.getDistinct() != null && select.getDistinct().getOnSelectItems() != null) {
                for (SelectItem<?> item : select.getDistinct().getOnSelectItems()) {
                    writer.expression(item.getExpression());
                }
            }
            if (select.getTop() != null) {
                writer.expression(select.getTop().getExpression());
            }
            if (select.getWindowDefinitions() != null) {
                for (WindowDefinition window : select.getWindowDefinitions()) {
                    window(window, writer);
                }
            }
            if (select.getOrderByElements() != null) {
                writer.orderBy = true;
                for (OrderByElement element : select.getOrderByElements()) {
                    writer.expression(element.getExpression());
                }
                writer.orderBy = false;
            }
            limits(select, writer);
            return columns;
        }

        private void window(WindowDefinition window, ColumnWriter writer) {
            writer.expression(window.getPartitionExpressionList());
            if (window.getOrderByElements() != null) {
                for (OrderByElement element : window.getOrderByElements()) {
                    writer.expression(element.getExpression());
                }
            }
            WindowElement element = window.getWindowElement();
            if (element != null) {
                if (element.getOffset() != null) {
                    writer.expression(element.getOffset().getExpression());
                }
                if (element.getRange() != null) {
                    for (WindowOffset offset : new WindowOffset[] { element.getRange().getStart(),
                            element.getRange().getEnd() }) {
                        if (offset != null) {
                            writer.expression(offset.getExpression());
                        }
                    }
                }
            }
        }

        private void fromItem(FromItem item, Scope scope, Scope outer, List<Join> joins) {
            if (item == null) {
                return;
            }
            if (item instanceof Table table) {
                table(table, scope);
            } else if (item instanceof ParenthesedSelect derived) {
                List<String> columns = select(derived, outer);
                Alias alias = derived.getAlias();
                if (alias != null && alias.getAliasColumns() != null && !alias.getAliasColumns().isEmpty()) {
                    columns = alias.getAliasColumns().stream().map(c -> referenceTo(c.name)).toList();
                }
                if (alias != null && alias.getName() != null) {
                    String key = CanonicalNames.lower(CanonicalNames.bare(alias.getName()));
                    scope.sources.add(new Source(key, null, true, index(columns), null, alias.getName()));
                }
            } else if (item instanceof ParenthesedFromItem nested) {
                int first = scope.sources.size();
                fromItem(nested.getFromItem(), scope, outer, joins);
                if (nested.getJoins() != null) {
                    for (Join join : nested.getJoins()) {
                        fromItem(join.getFromItem(), scope, outer, joins);
                        joins.add(join);
                    }
                }
                Alias alias = nested.getAlias();
                if (alias != null && alias.getName() != null) {
                    // a join with an alias offers the columns of the tables it joins
                    List<String> columns = new ArrayList<>();
                    for (Source source : scope.sources.subList(first, scope.sources.size())) {
                        source.columns().values().forEach(columns::addAll);
                    }
                    String key = CanonicalNames.lower(CanonicalNames.bare(alias.getName()));
                    scope.sources.add(new Source(key, null, true, index(columns), null, alias.getName()));
                }
            } else if (strict) {
                throw new CanonicalNames.UncheckedPartException(item.getClass().getSimpleName() + " " + item);
            }
        }

        private void table(Table table, Scope scope) {
            stripCurrentCatalog(table);
            String alias = table.getAlias() == null ? null : table.getAlias().getName();
            if (writtenUnqualified.contains(table)) {
                Source cte = cte(scope, table.getName());
                if (cte != null) {
                    if (CanonicalNames.isQuoted(table.getName())
                            && !CanonicalNames.bare(table.getName()).equals(cte.reference())) {
                        // the resolver took it for the CTE, the database would not
                        throw new CanonicalNames.QuotedNameMismatchException("table", table.getName(),
                                List.of(cte.reference()));
                    }
                    // a CTE, not a catalog table: the resolver must not have qualified it,
                    // and the reference is quoted, so it takes the case the CTE's name folds to
                    table.setSchemaName(null);
                    table.setDatabaseName(null);
                    table.setName(cte.reference());
                    if (alias == null) {
                        scope.sources.add(new Source(cte.key(), null, false, cte.columns(), cte.reference(),
                                cte.reference()));
                    } else {
                        String key = CanonicalNames.lower(CanonicalNames.bare(alias));
                        scope.sources.add(new Source(key, null, true, cte.columns(), null, alias));
                    }
                    checked.add(table);
                    return;
                }
            }
            if (names == null) {
                return;
            }
            Optional<TableEntry> entry = names.table(table.getSchemaName(), table.getName());
            if (entry.isEmpty()) {
                throw new CanonicalNames.NotInCatalogException("table", table.getFullyQualifiedName());
            }
            TableEntry found = entry.get();
            table.setName(found.name());
            if (!found.schema().isEmpty()) {
                // every catalog table carries its schema, in subqueries too: the statement
                // must not depend on the connection's default schema
                table.setSchemaName(found.schema());
            } else if (table.getSchemaName() != null) {
                table.setSchemaName(CanonicalNames.bare(table.getSchemaName()));
            }
            String key = CanonicalNames.lower(alias == null ? found.name() : CanonicalNames.bare(alias));
            scope.sources.add(new Source(key, found, alias != null, found.columnsByLowerName(), null, alias));
            checked.add(table);
        }

        private Source cte(Scope scope, String name) {
            String key = CanonicalNames.lower(CanonicalNames.bare(name));
            for (Scope s = scope; s != null; s = s.parent) {
                Source cte = s.ctes.get(key);
                if (cte != null) {
                    return cte;
                }
            }
            return null;
        }

        /**
         * The stars the resolver left in place (in a subquery of an expression, in a later
         * branch of a set operation), written out as the columns the catalog and the query
         * give their sources: a star must not reach a column the catalog does not show.
         */
        private List<SelectItem<?>> expandStars(List<SelectItem<?>> items, Scope scope) {
            List<SelectItem<?>> result = new ArrayList<>();
            for (SelectItem<?> item : items) {
                if (!(item.getExpression() instanceof AllColumns star)) {
                    result.add(item);
                    continue;
                }
                if (star.getTransformers() != null && !star.getTransformers().isEmpty()) {
                    throw new CanonicalNames.UncheckedPartException(star.toString());
                }
                List<Source> sources = scope.sources;
                if (star instanceof AllTableColumns tableStar) {
                    String key = CanonicalNames.lower(CanonicalNames.bare(tableStar.getTable().getName()));
                    sources = scope.sources.stream().filter(s -> s.key().equals(key)).limit(1).toList();
                }
                if (sources.isEmpty()) {
                    throw new CanonicalNames.UncheckedPartException(star.toString());
                }
                for (Source source : sources) {
                    if (source.columns().isEmpty()) {
                        throw new CanonicalNames.UncheckedPartException(star.toString());
                    }
                    for (List<String> spellings : source.columns().values()) {
                        for (String name : spellings) {
                            Column column = new Column();
                            column.setColumnName(name);
                            column.setTable(qualifier(source));
                            result.add(new SelectItem<>(column));
                        }
                    }
                }
            }
            return result;
        }

        /** The table a column the guard writes for a source is qualified with. */
        private Table qualifier(Source source) {
            if (source.table() != null && !source.aliased()) {
                TableEntry table = source.table();
                return table.schema().isEmpty() ? new Table(table.name()) : new Table(table.schema(), table.name());
            }
            return new Table(source.qualifier());
        }

        /**
         * How a column the query names by an alias is referred to: an unquoted alias
         * takes the case the database folds it to, a quoted one stays as written.
         */
        private String referenceTo(String alias) {
            return CanonicalNames.aliasReference(folding, alias);
        }

        private static Map<String, List<String>> index(List<String> columns) {
            Map<String, List<String>> index = new LinkedHashMap<>();
            for (String column : columns) {
                if (column != null) {
                    List<String> spellings = index.computeIfAbsent(CanonicalNames.lower(column), k -> new ArrayList<>());
                    if (!spellings.contains(column)) {
                        spellings.add(column);
                    }
                }
            }
            return index;
        }

        /** Writes the columns of one SELECT's expressions; subqueries get their own scope. */
        private final class ColumnWriter extends ExpressionVisitorAdapter<Void> {
            private final Scope scope;
            boolean orderBy;

            ColumnWriter(Scope scope) {
                this.scope = scope;
            }

            void expression(Expression expression) {
                if (expression != null) {
                    expression.accept(this, null);
                }
            }

            @Override
            public <S> Void visit(ParenthesedSelect select, S context) {
                Canonicaliser.this.select(select, scope);
                return null;
            }

            @Override
            public <S> Void visit(Select select, S context) {
                Canonicaliser.this.select(select, scope);
                return null;
            }

            @Override
            public <S> Void visit(Column column, S context) {
                Table table = column.getTable();
                String qualifier = table == null ? null : table.getName();
                if (qualifier == null || qualifier.isEmpty()) {
                    unqualified(column);
                    return null;
                }
                boolean fromStar = expanded.contains(column);
                if (fromStar) {
                    // the resolver quotes the parts of the qualifiers it writes for a * its
                    // own way, and breaks quoted names doing so: the qualifier only names the
                    // FROM item the column came from, whatever its quotes
                    table.setDatabaseName(CanonicalNames.bare(table.getDatabaseName()));
                    table.setSchemaName(CanonicalNames.bare(table.getSchemaName()));
                    table.setName(CanonicalNames.bare(qualifier));
                    qualifier = table.getName();
                }
                stripCurrentCatalog(table);
                Source source = null;
                if (table.getSchemaName() == null) {
                    source = source(CanonicalNames.lower(CanonicalNames.bare(qualifier)));
                } else {
                    if (fromStar) {
                        source = fromItem(table.getSchemaName(), qualifier);
                    }
                    if (source == null && names != null) {
                        TableEntry entry = names.table(table.getSchemaName(), qualifier).orElse(null);
                        source = entry == null ? null
                                : new Source(entry.name(), entry, false, entry.columnsByLowerName(), null, null);
                    }
                }
                if (source == null) {
                    if (strict) {
                        throw new CanonicalNames.NotInCatalogException("table", table.getFullyQualifiedName());
                    }
                    return null;
                }
                if (table.getSchemaName() == null && CanonicalNames.isQuoted(qualifier)) {
                    // a quoted qualifier names its table or CTE exactly; an alias is written
                    // as the query wrote it and the database resolves it
                    String exact = source.table() != null && !source.aliased() ? source.table().name()
                            : source.reference();
                    if (exact != null && !CanonicalNames.bare(qualifier).equals(exact)) {
                        throw new CanonicalNames.QuotedNameMismatchException("table", qualifier, List.of(exact));
                    }
                }
                if (source.table() != null && !source.aliased()) {
                    table.setName(source.table().name());
                    if (table.getSchemaName() != null) {
                        table.setSchemaName(source.table().schema().isEmpty()
                                ? CanonicalNames.bare(table.getSchemaName())
                                : source.table().schema());
                    }
                } else if (source.reference() != null) {
                    table.setName(source.reference());
                }
                Optional<String> name = CanonicalNames.pick(folding, "column", column.getColumnName(),
                        source.columns().get(CanonicalNames.lower(CanonicalNames.bare(column.getColumnName()))));
                if (name.isPresent()) {
                    column.setColumnName(name.get());
                } else if (strict) {
                    throw new CanonicalNames.NotInCatalogException("column", column.getFullyQualifiedName());
                }
                if (currentSchemaName != null && !currentSchemaName.isEmpty() && table.getSchemaName() != null
                        && currentSchemaName.equalsIgnoreCase(CanonicalNames.bare(table.getSchemaName()))) {
                    table.setSchemaName(null);
                }
                checked.add(column);
                return null;
            }

            /** The catalog table of a FROM item in scope, by schema and name ignoring case. */
            private Source fromItem(String schema, String name) {
                for (Scope s = scope; s != null; s = s.parent) {
                    for (Source source : s.sources) {
                        if (source.table() != null && source.table().name().equalsIgnoreCase(name)
                                && source.table().schema().equalsIgnoreCase(schema)) {
                            return source;
                        }
                    }
                }
                return null;
            }

            private Source source(String key) {
                for (Scope s = scope; s != null; s = s.parent) {
                    for (Source source : s.sources) {
                        if (source.key().equals(key)) {
                            return source;
                        }
                    }
                }
                return null;
            }

            /**
             * An unqualified column: in ORDER BY it may name an output column; otherwise
             * it belongs to the innermost SELECT whose sources have it, and is written
             * when those sources agree on its spelling.
             */
            private void unqualified(Column column) {
                String written = column.getColumnName();
                if (written == null) {
                    return;
                }
                String key = CanonicalNames.lower(CanonicalNames.bare(written));
                String alias = orderBy ? scope.outputAliases.get(key) : null;
                if (alias != null && CanonicalNames.refersToAlias(folding, written, alias)) {
                    // the same test took this entry out of the resolver's sight
                    // (OutputAliasOrdering): it must name the output column, nothing else
                    column.setColumnName(CanonicalNames.aliasReference(folding, alias));
                    checked.add(column);
                    return;
                }
                if (orderBy && scope.outputColumns != null) {
                    // ORDER BY behind a set operation names a column the set operation returns
                    Optional<String> output = CanonicalNames.pick(folding, "column", written,
                            index(scope.outputColumns).get(key));
                    if (output.isPresent()) {
                        column.setColumnName(output.get());
                        checked.add(column);
                        return;
                    }
                }
                CanonicalNames.QuotedNameMismatchException mismatch = null;
                for (Scope s = scope; s != null; s = s.parent) {
                    Map<String, Source> spellings = new LinkedHashMap<>();
                    int matching = 0;
                    for (Source source : s.sources) {
                        try {
                            Optional<String> spelling = CanonicalNames.pick(folding, "column", written,
                                    source.columns().get(key));
                            if (spelling.isPresent()) {
                                spellings.putIfAbsent(spelling.get(), source);
                                matching++;
                            }
                        } catch (CanonicalNames.AmbiguousNameException e) {
                            // two columns of one source differ only by case: the query's choice stands
                            checked.add(column);
                            return;
                        } catch (CanonicalNames.QuotedNameMismatchException e) {
                            // another source may have the quoted name exactly
                            mismatch = e;
                        }
                    }
                    if (spellings.isEmpty()) {
                        continue;
                    }
                    if (spellings.size() == 1) {
                        column.setColumnName(spellings.keySet().iterator().next());
                        if (strict && s != scope && matching == 1) {
                            qualifyFromOuter(column, spellings.values().iterator().next(), s);
                        }
                    }
                    // several sources have it: the database refuses it as ambiguous, or
                    // merges it (USING); either way only catalog columns can answer
                    checked.add(column);
                    return;
                }
                if (mismatch != null) {
                    throw mismatch;
                }
                if (strict) {
                    throw new CanonicalNames.NotInCatalogException("column", written);
                }
            }

            /**
             * A column found in an enclosing SELECT is written with that SELECT's table:
             * left bare, the database would take a column of an inner table first, and the
             * catalog may not show that inner table all of its columns. If an inner SELECT
             * has a source of the same name, the qualifier would name that one: refused.
             */
            private void qualifyFromOuter(Column column, Source source, Scope found) {
                for (Scope s = scope; s != found; s = s.parent) {
                    for (Source inner : s.sources) {
                        if (inner.key().equals(source.key())) {
                            throw new CanonicalNames.AmbiguousNameException("table", source.key(),
                                    List.of(source.key(), inner.key()));
                        }
                    }
                }
                column.setTable(qualifier(source));
            }
        }

        private void stripCurrentCatalog(Table table) {
            if (currentCatalogName != null && !currentCatalogName.isEmpty() && table.getDatabaseName() != null
                    && currentCatalogName.equalsIgnoreCase(CanonicalNames.bare(table.getDatabaseName()))) {
                table.setDatabaseName(null);
            }
        }
    }
}

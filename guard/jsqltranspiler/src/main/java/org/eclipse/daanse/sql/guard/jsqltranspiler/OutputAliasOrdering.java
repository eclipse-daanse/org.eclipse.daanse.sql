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

import org.eclipse.daanse.sql.dialect.api.IdentifierCaseFolding;

import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.ParenthesedFromItem;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.WithItem;

/**
 * ORDER BY entries that name an output column by its alias ({@code SELECT sum(x) AS total
 * ... ORDER BY total}).
 *
 * The resolver library resolves ORDER BY against the tables only and refuses such an
 * alias as an unknown column. SQL resolves an unqualified name in ORDER BY to the output
 * column first, and that column is validated with the select list. So these entries are
 * taken out while the statement is validated and resolved, and put back before it is
 * written. Only a bare, unqualified column name that equals an alias of the same select
 * list is taken out; everything else in ORDER BY is validated as before.
 */
final class OutputAliasOrdering {

    private record Detached(PlainSelect select, List<OrderByElement> original) {
    }

    private final List<Detached> detached = new ArrayList<>();
    private final IdentifierCaseFolding folding;

    private OutputAliasOrdering(IdentifierCaseFolding folding) {
        this.folding = folding;
    }

    /**
     * Takes the alias entries out of every SELECT of the statement. An unquoted entry
     * names an alias ignoring case; a quoted one only the alias's exact name, as the
     * database folds it.
     */
    static OutputAliasOrdering detach(Select select, IdentifierCaseFolding folding) {
        OutputAliasOrdering ordering = new OutputAliasOrdering(folding);
        ordering.select(select);
        return ordering;
    }

    /** Puts the entries back, in their original places. */
    void restore() {
        for (Detached d : detached) {
            d.select().setOrderByElements(d.original());
        }
    }

    private void select(Select select) {
        if (select == null) {
            return;
        }
        if (select.getWithItemsList() != null) {
            for (WithItem<?> item : select.getWithItemsList()) {
                select(item.getSelect());
            }
        }
        if (select instanceof PlainSelect plain) {
            plain(plain);
        } else if (select instanceof SetOperationList setOperation) {
            setOperation.getSelects().forEach(this::select);
        } else if (select instanceof ParenthesedSelect parenthesed) {
            select(parenthesed.getSelect());
        }
    }

    private void plain(PlainSelect select) {
        fromItem(select.getFromItem());
        if (select.getJoins() != null) {
            for (Join join : select.getJoins()) {
                fromItem(join.getFromItem());
                if (join.getOnExpressions() != null) {
                    join.getOnExpressions().forEach(this::expression);
                }
            }
        }
        List<String> aliases = new ArrayList<>();
        for (SelectItem<?> item : select.getSelectItems()) {
            expression(item.getExpression());
            if (item.getAlias() != null && item.getAlias().getName() != null) {
                aliases.add(item.getAlias().getName());
            }
        }
        expression(select.getWhere());
        expression(select.getHaving());
        List<OrderByElement> orderBy = select.getOrderByElements();
        if (orderBy == null || aliases.isEmpty()) {
            return;
        }
        List<OrderByElement> kept = new ArrayList<>();
        for (OrderByElement element : orderBy) {
            if (isAlias(element.getExpression(), aliases)) {
                continue;
            }
            expression(element.getExpression());
            kept.add(element);
        }
        if (kept.size() != orderBy.size()) {
            detached.add(new Detached(select, orderBy));
            select.setOrderByElements(kept.isEmpty() ? null : kept);
        }
    }

    private boolean isAlias(Expression expression, List<String> aliases) {
        return expression instanceof Column column
                && (column.getTable() == null || column.getTable().getName() == null)
                && column.getColumnName() != null
                && aliases.stream().anyMatch(a -> CanonicalNames.refersToAlias(folding, column.getColumnName(), a));
    }

    private void fromItem(FromItem item) {
        if (item instanceof ParenthesedSelect derived) {
            select(derived.getSelect());
        } else if (item instanceof ParenthesedFromItem nested) {
            fromItem(nested.getFromItem());
            if (nested.getJoins() != null) {
                nested.getJoins().forEach(join -> fromItem(join.getFromItem()));
            }
        }
    }

    private void expression(Expression expression) {
        if (expression == null) {
            return;
        }
        expression.accept(new ExpressionVisitorAdapter<Void>() {
            @Override
            public <S> Void visit(ParenthesedSelect select, S context) {
                OutputAliasOrdering.this.select(select.getSelect());
                return null;
            }

            @Override
            public <S> Void visit(Select select, S context) {
                OutputAliasOrdering.this.select(select);
                return null;
            }
        }, null);
    }
}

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

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.AllTableColumns;

/**
 * The last net of the guard: every table and every column of a statement must have been
 * checked against the catalog.
 *
 * The walks that check names follow the clauses they know. A clause they do not know (a
 * new syntax, a dialect's own clause) would carry its tables and columns past them. This
 * walk does not follow clauses: it reads every field of the parsed statement, so it finds
 * each table and column wherever it sits, and names those no check has seen.
 */
final class UncheckedParts {

    private static final String MODEL_PACKAGE = "net.sf.jsqlparser.";
    private static final String PARSER_PACKAGE = "net.sf.jsqlparser.parser.";

    private UncheckedParts() {
    }

    /**
     * The tables and columns of the statement that are not in {@code checked}. The table a
     * column or a {@code t.*} is qualified by is the column's own: it is not a table of
     * its own, and is left out. A table the resolver attached as resolved is left out too.
     */
    static List<Object> of(Object statement, Set<Object> checked) {
        List<Object> unchecked = new ArrayList<>();
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Object> todo = new ArrayDeque<>();
        todo.push(statement);
        while (!todo.isEmpty()) {
            Object node = todo.pop();
            if (!seen.add(node)) {
                continue;
            }
            if ((node instanceof Table || node instanceof Column) && !checked.contains(node)) {
                unchecked.add(node);
            }
            if (node instanceof Collection<?> collection) {
                collection.stream().filter(o -> o != null).forEach(todo::push);
                continue;
            }
            if (node instanceof Map<?, ?> map) {
                map.values().stream().filter(o -> o != null).forEach(todo::push);
                continue;
            }
            Class<?> type = node.getClass();
            if (type.isArray()) {
                if (!type.getComponentType().isPrimitive()) {
                    for (int i = 0; i < Array.getLength(node); i++) {
                        Object element = Array.get(node, i);
                        if (element != null) {
                            todo.push(element);
                        }
                    }
                }
                continue;
            }
            if (!isModel(type)) {
                continue;
            }
            for (Class<?> c = type; c != null && isModel(c); c = c.getSuperclass()) {
                for (Field field : c.getDeclaredFields()) {
                    if (skip(node, field)) {
                        continue;
                    }
                    Object value = read(field, node);
                    if (value != null) {
                        todo.push(value);
                    }
                }
            }
        }
        return unchecked;
    }

    private static boolean isModel(Class<?> type) {
        String name = type.getName();
        return name.startsWith(MODEL_PACKAGE) && !name.startsWith(PARSER_PACKAGE);
    }

    private static boolean skip(Object node, Field field) {
        int modifiers = field.getModifiers();
        if (Modifier.isStatic(modifiers) || Modifier.isTransient(modifiers)) {
            return true;
        }
        Class<?> type = field.getType();
        if (type.isPrimitive() || type == String.class || type.isEnum()
                || type.getName().startsWith(PARSER_PACKAGE)) {
            return true;
        }
        String name = field.getName();
        if ("resolvedTable".equals(name)) {
            return true;
        }
        return "table".equals(name) && (node instanceof Column || node instanceof AllTableColumns);
    }

    private static Object read(Field field, Object node) {
        try {
            field.setAccessible(true);
            return field.get(node);
        } catch (ReflectiveOperationException | RuntimeException e) {
            // a field that cannot be read cannot be shown to be checked
            throw new CanonicalNames.UncheckedPartException(node.getClass().getSimpleName());
        }
    }
}

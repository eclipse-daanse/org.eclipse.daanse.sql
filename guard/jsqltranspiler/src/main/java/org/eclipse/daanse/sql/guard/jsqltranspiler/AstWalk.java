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
import java.util.function.Consumer;

import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.AllTableColumns;

/**
 * Visits every node of a parsed statement by reading its fields, in a fixed order: the
 * fields of each class as it declares them, superclass fields after, the elements of a list
 * in their order. It does not follow clauses, so it reaches a node wherever the statement
 * puts it, also in a clause no visitor of the parser knows.
 *
 * It skips what is not part of the statement's text: the parser's own tree, the table the
 * resolver attached as resolved, and the table a column or {@code t.*} is qualified by,
 * which belongs to that column.
 */
final class AstWalk {

    private static final String MODEL_PACKAGE = "net.sf.jsqlparser.";
    private static final String PARSER_PACKAGE = "net.sf.jsqlparser.parser.";

    /** A node that a walk could not read: it cannot be shown to be harmless. */
    static final class UnreadableNodeException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        UnreadableNodeException(String type) {
            super("the guard cannot read a part of type " + type);
        }
    }

    private AstWalk() {
    }

    /** Each node of the statement once, depth first, in a fixed order. */
    static void walk(Object root, Consumer<Object> visitor) {
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Object> todo = new ArrayDeque<>();
        todo.push(root);
        while (!todo.isEmpty()) {
            Object node = todo.pop();
            if (!seen.add(node)) {
                continue;
            }
            List<Object> children = new ArrayList<>();
            if (node instanceof Collection<?> collection) {
                collection.stream().filter(o -> o != null).forEach(children::add);
            } else if (node instanceof Map<?, ?> map) {
                map.values().stream().filter(o -> o != null).forEach(children::add);
            } else if (node.getClass().isArray()) {
                if (!node.getClass().getComponentType().isPrimitive()) {
                    for (int i = 0; i < Array.getLength(node); i++) {
                        Object element = Array.get(node, i);
                        if (element != null) {
                            children.add(element);
                        }
                    }
                }
            } else if (isModel(node.getClass())) {
                visitor.accept(node);
                List<Class<?>> hierarchy = new ArrayList<>();
                for (Class<?> c = node.getClass(); c != null && isModel(c); c = c.getSuperclass()) {
                    hierarchy.add(c);
                }
                for (Class<?> c : hierarchy) {
                    for (Field field : c.getDeclaredFields()) {
                        if (!skip(node, field)) {
                            Object value = read(field, node);
                            if (value != null) {
                                children.add(value);
                            }
                        }
                    }
                }
            } else {
                continue;
            }
            // pushed in reverse so that they are visited in their order
            for (int i = children.size() - 1; i >= 0; i--) {
                todo.push(children.get(i));
            }
        }
    }

    static boolean isModel(Class<?> type) {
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

    /** A field of a node, read by reflection; a field that cannot be read refuses the statement. */
    static Object read(Field field, Object node) {
        try {
            field.setAccessible(true);
            return field.get(node);
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new UnreadableNodeException(node.getClass().getSimpleName());
        }
    }

    /** A declared field of a node's class or its superclasses, or {@code null}. */
    static Object field(Object node, String name) {
        for (Class<?> c = node.getClass(); c != null && isModel(c); c = c.getSuperclass()) {
            try {
                return read(c.getDeclaredField(name), node);
            } catch (NoSuchFieldException e) {
                // look in the superclass
            }
        }
        return null;
    }
}

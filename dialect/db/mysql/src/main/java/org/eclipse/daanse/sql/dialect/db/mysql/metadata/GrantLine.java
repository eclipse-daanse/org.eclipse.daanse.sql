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
 *   Stefan Bischof (bipolis.org) - initial
 */
package org.eclipse.daanse.sql.dialect.db.mysql.metadata;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A line of {@code SHOW GRANTS} on MySQL and MariaDB that grants rights on one table or one
 * routine, read with a strict pattern:
 *
 * <pre>
 * GRANT SELECT, UPDATE (`qty`) ON `shop`.`orders` TO `clerk`@`%` WITH GRANT OPTION
 * GRANT EXECUTE ON FUNCTION `stock`.`f` TO `r_reader`
 * </pre>
 *
 * Each privilege may name the columns it holds for. Every other line is no such grant: a grant on
 * every object ({@code ON *.*}) or every object of a schema ({@code ON `shop`.*}), of a role, of a
 * proxy, {@code SET DEFAULT ROLE}, and any line the pattern does not hold. The privileges a line
 * grants on every object, and those it revokes, are read apart: {@link #onEveryObject},
 * {@link #revoked}.
 */
public final class GrantLine {

    /** What a line grants rights on. */
    public enum Kind {
        /** A table or view. */
        TABLE,
        /** A function. */
        FUNCTION,
        /** A procedure. */
        PROCEDURE
    }

    /**
     * A privilege, with the columns it holds for.
     *
     * @param name    as the line spells it: {@code SELECT}, {@code SHOW VIEW}
     * @param columns the columns, unquoted; none for the whole object
     */
    public record Privilege(String name, List<String> columns) {
    }

    /**
     * The rights a line grants on one object.
     *
     * @param kind       what the object is
     * @param schema     the object's schema, unquoted
     * @param object     the object, unquoted
     * @param privileges the privileges, in the order of the line
     * @param grantee    the user or role, unquoted and without the host
     * @param grantable  whether the line ends {@code WITH GRANT OPTION}
     */
    public record Grant(Kind kind, String schema, String object, List<Privilege> privileges, String grantee,
            boolean grantable) {
    }

    private static final String IDENTIFIER = "`(?:[^`]|``)+`";

    private static final Pattern LINE = Pattern.compile("GRANT (?<privileges>.+?) ON (?:(?<kind>FUNCTION|PROCEDURE) )?"
            + "(?<schema>" + IDENTIFIER + ")\\.(?<object>" + IDENTIFIER + ") TO (?<grantee>" + IDENTIFIER
            + ")(?:@" + IDENTIFIER + ")?(?<option> WITH GRANT OPTION)?");

    private static final Pattern PRIVILEGE = Pattern
            .compile("(?<name>[A-Z]+(?: [A-Z]+)*)(?: \\((?<columns>" + IDENTIFIER + "(?:, " + IDENTIFIER + ")*)\\))?");

    private static final Pattern COLUMN = Pattern.compile(IDENTIFIER);

    /** A name of a privilege, MySQL's dynamic privileges with their underscores among them. */
    private static final String PRIVILEGE_NAME = "[A-Z_]+(?: [A-Z_]+)*";

    private static final Pattern PRIVILEGE_LIST = Pattern
            .compile(PRIVILEGE_NAME + "(?: ?, ?" + PRIVILEGE_NAME + ")*");

    private static final Pattern EVERY_OBJECT = Pattern.compile("GRANT (?<privileges>.+?) ON \\*\\.\\* TO .+");

    private static final Pattern REVOKE = Pattern.compile("REVOKE (?<privileges>.+?) ON .+ FROM .+");

    private GrantLine() {
    }

    /**
     * The privileges {@code line} grants on every object, {@code ON *.*}, in capitals, as MySQL and
     * MariaDB write them:
     *
     * <pre>
     * GRANT SELECT, SHOW VIEW, TRIGGER ON *.* TO `catalog_reader`@`%`
     * GRANT SHOW_ROUTINE,XA_RECOVER_ADMIN ON *.* TO `root`@`localhost`
     * GRANT ALL PRIVILEGES ON *.* TO `root`@`localhost` WITH GRANT OPTION
     * </pre>
     *
     * {@code ALL PRIVILEGES} is {@code ALL}. None for every other line.
     */
    static Set<String> onEveryObject(String line) {
        return privileges(EVERY_OBJECT, line);
    }

    /**
     * The privileges {@code line} revokes, in capitals: MySQL, where {@code partial_revokes} is on,
     * shows a privilege granted on every object and revoked on a schema as such a line,
     * {@code REVOKE TRIGGER ON `vault`.* FROM `catalog_reader`@`%`}. None for every other line.
     */
    static Set<String> revoked(String line) {
        return privileges(REVOKE, line);
    }

    private static Set<String> privileges(Pattern pattern, String line) {
        if (line == null) {
            return Set.of();
        }
        Matcher matcher = pattern.matcher(line.strip());
        if (!matcher.matches() || !PRIVILEGE_LIST.matcher(matcher.group("privileges")).matches()) {
            return Set.of();
        }
        Set<String> privileges = new LinkedHashSet<>();
        for (String item : matcher.group("privileges").split(",")) {
            String privilege = item.strip();
            privileges.add("ALL PRIVILEGES".equals(privilege) ? "ALL" : privilege);
        }
        return privileges;
    }

    /** The grant {@code line} holds, or none where it is no grant on one table or routine. */
    static Optional<Grant> parse(String line) {
        if (line == null) {
            return Optional.empty();
        }
        Matcher matcher = LINE.matcher(line.strip());
        if (!matcher.matches()) {
            return Optional.empty();
        }
        List<Privilege> privileges = new ArrayList<>();
        for (String item : items(matcher.group("privileges"))) {
            Matcher privilege = PRIVILEGE.matcher(item);
            if (!privilege.matches()) {
                return Optional.empty();
            }
            List<String> columns = new ArrayList<>();
            if (privilege.group("columns") != null) {
                Matcher column = COLUMN.matcher(privilege.group("columns"));
                while (column.find()) {
                    columns.add(unquote(column.group()));
                }
            }
            privileges.add(new Privilege(privilege.group("name"), List.copyOf(columns)));
        }
        String kind = matcher.group("kind");
        return Optional.of(new Grant(kind == null ? Kind.TABLE : Kind.valueOf(kind), unquote(matcher.group("schema")),
                unquote(matcher.group("object")), List.copyOf(privileges), unquote(matcher.group("grantee")),
                matcher.group("option") != null));
    }

    /** The privileges of a list, split at each comma outside a column list and a quoted name. */
    private static List<String> items(String privileges) {
        List<String> items = new ArrayList<>();
        int depth = 0;
        boolean quoted = false;
        int start = 0;
        for (int i = 0; i < privileges.length(); i++) {
            char c = privileges.charAt(i);
            if (c == '`') {
                quoted = !quoted;
            } else if (!quoted && c == '(') {
                depth++;
            } else if (!quoted && c == ')') {
                depth--;
            } else if (!quoted && depth == 0 && c == ',') {
                items.add(privileges.substring(start, i).strip());
                start = i + 1;
            }
        }
        items.add(privileges.substring(start).strip());
        return items;
    }

    /** A name without its backquotes, a doubled backquote in it single. */
    private static String unquote(String identifier) {
        return identifier.substring(1, identifier.length() - 1).replace("``", "`");
    }
}

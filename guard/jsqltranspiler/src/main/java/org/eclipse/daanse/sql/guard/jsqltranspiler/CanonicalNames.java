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
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.eclipse.daanse.sql.dialect.api.IdentifierCaseFolding;
import org.eclipse.daanse.sql.guard.api.elements.DatabaseCatalog;
import org.eclipse.daanse.sql.guard.api.elements.DatabaseColumn;
import org.eclipse.daanse.sql.guard.api.elements.DatabaseSchema;
import org.eclipse.daanse.sql.guard.api.elements.DatabaseTable;

/**
 * The real names of the schemas, tables and columns a guard may reference, with the
 * spelling the database uses.
 *
 * The resolver library matches names case-insensitively and keeps the query's spelling;
 * the database does not. This index answers, for a name as a query wrote it, the name
 * as the database has it, so the guard can write every object the way the database
 * names it.
 *
 * Matching rule for one name part:
 * <ul>
 * <li>A <strong>quoted</strong> name ({@code "x"}, {@code `x`}, {@code [x]}) matches only
 * the object with exactly that name. If the catalog has the name only in another case,
 * the query is refused: whoever quotes a name means that name.</li>
 * <li>An <strong>unquoted</strong> name matches first as the database resolves it, folded
 * by the dialect (upper case on Oracle, H2 and Derby, lower case on PostgreSQL); then as
 * written; then the single object whose name matches ignoring case. When objects differ
 * only by case and none of these picks one, the name is ambiguous and refused.</li>
 * </ul>
 * The index holds only what the guard was given, which is what the caller may see, so
 * nothing outside the caller's grants can be named through it.
 */
final class CanonicalNames {

    /** A name the guard cannot map to exactly one object. */
    abstract static sealed class NameException extends RuntimeException
            permits AmbiguousNameException, QuotedNameMismatchException, NotInCatalogException,
            UncheckedPartException {
        private static final long serialVersionUID = 1L;

        NameException(String message) {
            super(message);
        }
    }

    /** An unquoted name part that matches several objects differing only by case. */
    static final class AmbiguousNameException extends NameException {
        private static final long serialVersionUID = 1L;

        AmbiguousNameException(String kind, String written, Collection<String> candidates) {
            super(kind + " " + written + " is ambiguous: " + String.join(", ", candidates));
        }
    }

    /** A quoted name part whose object exists only in another case. */
    static final class QuotedNameMismatchException extends NameException {
        private static final long serialVersionUID = 1L;

        QuotedNameMismatchException(String kind, String written, Collection<String> candidates) {
            super(kind + " " + written + " not found: a quoted name must match exactly, there is only "
                    + String.join(", ", candidates));
        }
    }

    /** A table or column the catalog does not hold: nothing outside it may be named. */
    static final class NotInCatalogException extends NameException {
        private static final long serialVersionUID = 1L;

        NotInCatalogException(String kind, String written) {
            super(kind + " " + written + " not found in the catalog");
        }
    }

    /**
     * A part of the statement the guard cannot check against the catalog, such as a table
     * function, a {@code TABLE} statement or a star it cannot expand: it is refused.
     */
    static final class UncheckedPartException extends NameException {
        private static final long serialVersionUID = 1L;

        UncheckedPartException(String part) {
            super("the guard cannot check " + part);
        }
    }

    record TableEntry(String schema, String name, Map<String, List<String>> columnsByLowerName) {
    }

    private final String currentSchemaName;
    private final IdentifierCaseFolding folding;
    private final Map<String, List<String>> schemasByLowerName = new LinkedHashMap<>();
    /** schema (real spelling) -> lower table name -> tables with that name */
    private final Map<String, Map<String, List<TableEntry>>> tables = new LinkedHashMap<>();

    CanonicalNames(String currentSchemaName, DatabaseCatalog catalog, IdentifierCaseFolding folding) {
        this.currentSchemaName = currentSchemaName;
        this.folding = folding;
        for (DatabaseSchema schema : catalog.getDatabaseSchemas()) {
            String schemaName = schema.getName() == null ? "" : schema.getName();
            add(schemasByLowerName, schemaName);
            Map<String, List<TableEntry>> byName = tables.computeIfAbsent(schemaName, k -> new LinkedHashMap<>());
            for (DatabaseTable table : schema.getDatabaseTables()) {
                Map<String, List<String>> columns = new LinkedHashMap<>();
                for (DatabaseColumn column : table.getDatabaseColumns()) {
                    add(columns, column.getName());
                }
                byName.computeIfAbsent(lower(table.getName()), k -> new ArrayList<>())
                        .add(new TableEntry(schemaName, table.getName(), columns));
            }
        }
    }

    private static void add(Map<String, List<String>> index, String name) {
        List<String> list = index.computeIfAbsent(lower(name), k -> new ArrayList<>());
        if (!list.contains(name)) {
            list.add(name);
        }
    }

    static String lower(String name) {
        return name == null ? "" : name.toLowerCase(Locale.ROOT);
    }

    /** A name part as written, without any quote characters ("x", `x`, [x]). */
    static String bare(String written) {
        if (written == null) {
            return null;
        }
        return written.replace("\"", "").replace("`", "").replace("[", "").replace("]", "");
    }

    /** Whether a name part was written with quote characters. */
    static boolean isQuoted(String written) {
        return written != null && !written.equals(bare(written));
    }

    /**
     * The name an alias the query defines is referred to by: an unquoted alias takes the
     * case the database folds it to, a quoted one stays as written.
     */
    static String aliasReference(IdentifierCaseFolding folding, String alias) {
        String bare = bare(alias);
        return isQuoted(alias) || folding == null ? bare : folding.fold(bare);
    }

    /**
     * Whether a name the query wrote refers to an alias the query defines: unquoted, it
     * matches ignoring case; quoted, only the alias's exact reference.
     */
    static boolean refersToAlias(IdentifierCaseFolding folding, String written, String alias) {
        if (written == null || alias == null) {
            return false;
        }
        if (isQuoted(written)) {
            return bare(written).equals(aliasReference(folding, alias));
        }
        return lower(bare(written)).equals(lower(bare(alias)));
    }

    /**
     * The single candidate for a written name by the matching rule; empty when there is
     * no candidate. The candidates are the names equal to the written one ignoring case.
     */
    static Optional<String> pick(IdentifierCaseFolding folding, String kind, String written,
            List<String> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return Optional.empty();
        }
        String name = bare(written);
        if (isQuoted(written)) {
            if (candidates.contains(name)) {
                return Optional.of(name);
            }
            throw new QuotedNameMismatchException(kind, written, candidates);
        }
        String folded = folding == null ? name : folding.fold(name);
        if (candidates.contains(folded)) {
            return Optional.of(folded);
        }
        if (candidates.contains(name)) {
            return Optional.of(name);
        }
        if (candidates.size() == 1) {
            return Optional.of(candidates.get(0));
        }
        throw new AmbiguousNameException(kind, written, candidates);
    }

    /** The schema as the database names it, for a written schema part. */
    Optional<String> schema(String written) {
        return pick(folding, "schema", written, schemasByLowerName.get(lower(bare(written))));
    }

    /**
     * The table as the database names it. With a schema part, only that schema is
     * searched; without one, the current schema, then a schema-less (unnamed) schema.
     */
    Optional<TableEntry> table(String writtenSchema, String writtenTable) {
        List<String> schemaNames = new ArrayList<>();
        if (writtenSchema != null && !bare(writtenSchema).isEmpty()) {
            schema(writtenSchema).ifPresent(schemaNames::add);
        } else {
            if (currentSchemaName != null) {
                schema(currentSchemaName).ifPresent(schemaNames::add);
            }
            if (tables.containsKey("")) {
                schemaNames.add("");
            }
        }
        for (String schemaName : schemaNames) {
            List<TableEntry> candidates = tables.getOrDefault(schemaName, Map.of()).get(lower(bare(writtenTable)));
            if (candidates == null || candidates.isEmpty()) {
                continue;
            }
            Optional<String> name = pick(folding, "table", writtenTable,
                    candidates.stream().map(TableEntry::name).toList());
            if (name.isPresent()) {
                return candidates.stream().filter(t -> t.name().equals(name.get())).findFirst();
            }
        }
        return Optional.empty();
    }
}

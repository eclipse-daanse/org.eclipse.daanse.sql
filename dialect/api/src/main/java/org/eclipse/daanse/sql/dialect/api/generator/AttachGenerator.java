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
 *   Stefan Bischof (bipolis.org) - initial
 */
package org.eclipse.daanse.sql.dialect.api.generator;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Makes a second database visible to the current connection under an alias
 * (DuckDB and SQLite {@code ATTACH}), so one statement can read from it and
 * write to the current one — a set-based {@code INSERT ... SELECT} across two
 * databases without moving rows through the client. The default is empty;
 * callers then stream the rows.
 */
public interface AttachGenerator {

    /**
     * The statement attaching the database at {@code location} as
     * {@code alias}; tables are then addressed as {@code alias.schema.table}.
     *
     * @param location the database as the engine names it (for file databases
     *                 the file path)
     */
    default Optional<String> attach(String alias, String location, boolean readOnly) {
        return Optional.empty();
    }

    /** The statement detaching {@code alias}. */
    default Optional<String> detach(String alias) {
        return Optional.empty();
    }

    /**
     * The name the engine gives the database at {@code location} once it is
     * open — the catalog its own tables live in.
     */
    default Optional<String> catalogName(String location) {
        return Optional.empty();
    }

    /**
     * Statements that let two-part names ({@code schema.table}) resolve in
     * {@code catalogs} — catalog to its schemas, searched in order — so a
     * statement written for one database reads the attached one unchanged.
     * Schema names must be unique across the catalogs.
     */
    default List<String> resolveSchemas(Map<String, List<String>> catalogs) {
        return List.of();
    }

    /** Statements that undo {@link #resolveSchemas}. */
    default List<String> restoreSchemas() {
        return List.of();
    }

    /** Whether this dialect can attach databases. */
    default boolean supportsAttach() {
        return false;
    }
}

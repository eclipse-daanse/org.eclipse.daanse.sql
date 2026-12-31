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

    /** Whether this dialect can attach databases. */
    default boolean supportsAttach() {
        return false;
    }
}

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
package org.eclipse.daanse.sql.dialect.api.generator;

import java.util.List;
import java.util.Optional;

/**
 * Statements that let several reads see the database as of one moment: a read-only transaction on a first
 * connection, and, where the database allows it, further connections that join the same moment. Every statement
 * runs on a connection whose auto-commit is off, before its first read.
 */
public interface ConsistentReadGenerator {

    /** How far one moment reaches. */
    enum Sharing {
        /** Further connections can join the moment of the first; reads may run in parallel. */
        CONNECTIONS,
        /**
         * Every statement names the moment itself ({@link ConsistentReadGenerator#tableAt}): any connection reads
         * it, none joins, reads may run in parallel. Only a read of a table can name it; where a source cannot, the
         * reads run one after the other on the first connection, whose transaction
         * ({@link ConsistentReadGenerator#begin()}) holds on the moment it was opened.
         */
        STATEMENTS,
        /** The moment holds on its own connection only; reads run one after the other on it. */
        ONE_CONNECTION,
        /** The database offers no fixed moment for a read. */
        NONE
    }

    /** How far a moment reaches on this database. */
    default Sharing sharing() {
        return Sharing.NONE;
    }

    /** Statements that make the transaction of the first connection read only and of fixed moment. */
    default List<String> begin() {
        return List.of();
    }

    /**
     * A query of one row and one column, run right after {@link #begin()}: it fixes the moment and names it. The
     * name is what {@link #join(String)} and {@link #tableAt(String, String)} take; where no further connection can
     * join, it only tells which moment a read showed.
     */
    default Optional<String> momentQuery() {
        return Optional.empty();
    }

    /**
     * The table {@code table}, as a FROM clause names it, as of the moment {@code moment} names, where every
     * statement names the moment ({@link Sharing#STATEMENTS}); elsewhere the table itself.
     */
    default String tableAt(String table, String moment) {
        return table;
    }

    /** Statements that put a further connection on the moment {@code moment} names. */
    default List<String> join(String moment) {
        return List.of();
    }

    /**
     * Whether the first connection runs {@link #join(String)} too: where reading the moment only names it and does
     * not put the connection on it.
     */
    default boolean firstJoins() {
        return false;
    }

    /**
     * Statements that take a connection off the moment, where the moment outlives a rollback; they run before the
     * connection is given back or joins again.
     */
    default List<String> end() {
        return List.of();
    }
}

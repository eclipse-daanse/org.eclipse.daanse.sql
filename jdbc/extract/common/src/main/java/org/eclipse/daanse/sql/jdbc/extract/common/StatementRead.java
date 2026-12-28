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
package org.eclipse.daanse.sql.jdbc.extract.common;

import java.util.Objects;

/**
 * A statement of any form (joins, groupings, a dialect's own syntax), read as it is written and never cut: one part,
 * one connection, on the same moment as the other sources.
 *
 * @param name the name its rows are handed on under
 * @param sql  the statement
 */
public record StatementRead(String name, String sql) implements Source {

    /** Checks the components. */
    public StatementRead {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(sql, "sql");
    }
}

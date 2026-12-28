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
 * One column of a part, as a sink sees it.
 *
 * @param name      the label the database gives the column
 * @param kind      the kind of its values
 * @param precision for {@link ColumnKind#DECIMAL}: the digits, 1 to 38, or 0 when the database declares no bound
 *                  that fits; otherwise 0
 * @param scale     for {@link ColumnKind#DECIMAL} with a precision: the digits after the point; otherwise 0
 */
public record Column(String name, ColumnKind kind, int precision, int scale) {

    /** Checks the components. */
    public Column {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(kind, "kind");
    }

    /** A column of a kind without precision. */
    public static Column of(String name, ColumnKind kind) {
        return new Column(name, kind, 0, 0);
    }
}

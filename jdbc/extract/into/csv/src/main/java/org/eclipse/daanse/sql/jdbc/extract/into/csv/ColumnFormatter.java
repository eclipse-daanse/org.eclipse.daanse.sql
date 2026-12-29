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
package org.eclipse.daanse.sql.jdbc.extract.into.csv;

import org.eclipse.daanse.sql.jdbc.extract.common.Column;

/**
 * The text of one value of one column, for a column that needs its own form (a currency, a code list). A plain
 * function, so that a transformation outside this repository can supply it.
 */
@FunctionalInterface
public interface ColumnFormatter {

    /**
     * @param column the column: name and kind
     * @param value  the value in the Java form of its kind, never {@code null} (a null is written as the null text)
     */
    String format(Column column, Object value);
}

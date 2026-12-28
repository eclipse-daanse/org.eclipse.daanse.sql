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

import java.util.Optional;

import org.eclipse.daanse.sql.model.schema.TableReference;

/** What the database knows about the size of a table without reading it. */
public interface TableStatisticsGenerator {

    /**
     * A query of one row with two numbers, read from the statistics of the database without scanning the table:
     * about how many rows {@code table} holds and how many bytes it takes. Either may be negative where it is not
     * known; no row means the table is not known.
     *
     * @param table the table as the database stores its name
     * @return the query, or empty when the database keeps no such statistics
     */
    default Optional<String> estimateQuery(TableReference table) {
        return Optional.empty();
    }
}

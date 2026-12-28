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
package org.eclipse.daanse.sql.jdbc.extract.into.common;

import org.eclipse.daanse.sql.jdbc.extract.common.ExtractPlanner;

/**
 * How many rows go into one file of a file target, from what is known about a source: the file should reach about
 * {@code targetFileBytes} on disk, where a row takes {@code compression} times its size in the database.
 *
 * @param targetFileBytes the size a file reaches before it is completed and handed on
 * @param compression     the size of a row in the file against its size in the database
 */
public record FileSizing(long targetFileBytes, double compression) {

    /** Checks the components. */
    public FileSizing {
        if (targetFileBytes < 1 || compression <= 0) {
            throw new IllegalArgumentException("file size and compression must be positive");
        }
    }

    /** Files of 256 MB, a row in the file a quarter of its size in the database (measured for Parquet with zstd). */
    public static FileSizing defaults() {
        return new FileSizing(256L << 20, 0.25);
    }

    /** The rows of one file of {@code source}. */
    public long rowsPerFile(ExtractPlanner.Estimate source) {
        return Math.max(1, (long) (targetFileBytes / (source.rowBytes() * compression)));
    }
}

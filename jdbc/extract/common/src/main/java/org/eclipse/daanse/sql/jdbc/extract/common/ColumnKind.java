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

/**
 * What kind of value a column holds, as an extract hands it to a sink: each kind has one Java form in a
 * {@link ColumnBatch}.
 */
public enum ColumnKind {
    /** A whole number of up to 64 bits: {@code long}. */
    LONG,
    /** A whole number of up to 32 bits: {@code int}. */
    INT,
    /** A floating point number of 64 bits: {@code double}. */
    DOUBLE,
    /** A floating point number of 32 bits: {@code float}. */
    FLOAT,
    /** {@code boolean}. */
    BOOLEAN,
    /** An exact number: {@link java.math.BigDecimal}; see {@link Column#precision()}. */
    DECIMAL,
    /** {@link java.time.LocalDate}. */
    DATE,
    /** {@link java.time.LocalTime}. */
    TIME,
    /** A timestamp without zone: {@link java.time.LocalDateTime}. */
    TIMESTAMP,
    /** A point in time: {@link java.time.OffsetDateTime}. */
    TIMESTAMP_TZ,
    /** {@code byte[]}. */
    BINARY,
    /** Text, and every value without a kind of its own (arrays, documents, intervals): {@link String}. */
    TEXT
}

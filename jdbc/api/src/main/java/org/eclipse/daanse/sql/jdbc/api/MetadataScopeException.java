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
package org.eclipse.daanse.sql.jdbc.api;

import java.io.Serial;
import java.sql.SQLException;

/**
 * A snapshot was asked for in a scope the connection may not read, and the caller wanted no
 * fallback: thrown before anything is read. Names the database product, the scope asked for, the
 * scope the connection may read and the right it lacks.
 */
public class MetadataScopeException extends SQLException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final String product;
    private final MetadataScope requested;
    private final MetadataScope available;
    private final String requirement;

    /**
     * @param product     the database product, as the driver names it
     * @param requested   the scope asked for
     * @param available   the scope the connection may read
     * @param requirement the right the connection lacks for {@code requested}, in words
     */
    public MetadataScopeException(String product, MetadataScope requested, MetadataScope available,
            String requirement) {
        super(message(product, requested, available, requirement));
        this.product = product;
        this.requested = requested;
        this.available = available;
        this.requirement = requirement;
    }

    private static String message(String product, MetadataScope requested, MetadataScope available,
            String requirement) {
        return "The connection to " + product + " may not read the metadata in scope " + requested
                + ", only in scope " + available + "; scope " + requested + " needs " + requirement;
    }

    /** @return the database product, as the driver names it */
    public String product() {
        return product;
    }

    /** @return the scope asked for */
    public MetadataScope requested() {
        return requested;
    }

    /** @return the scope the connection may read */
    public MetadataScope available() {
        return available;
    }

    /** @return the right the connection lacks for the scope asked for, in words */
    public String requirement() {
        return requirement;
    }
}

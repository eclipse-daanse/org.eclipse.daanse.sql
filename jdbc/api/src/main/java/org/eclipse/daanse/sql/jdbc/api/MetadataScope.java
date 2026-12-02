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

/**
 * From whose point of view a database is read. A {@link MetadataProvider} reads in one scope; a
 * snapshot is taken in one scope as a whole, never part in one and part in the other.
 */
public enum MetadataScope {

    /**
     * The whole database of the connection, as its administrator sees it: every schema with every
     * table, view, key, constraint, index, trigger and routine, every user and role, every
     * membership and every grant. The connection needs the right to read the whole catalog
     * ({@link MetadataProvider#scopeRequirement()}); where it lacks it, the provider reads in
     * {@link #USER} instead.
     */
    DATABASE,

    /**
     * What the connected user may see: the schemas and objects it has a right on, also in schemas
     * of others, the roles it holds, its memberships and the grants that concern it. What it may
     * not see is left out, without an error.
     */
    USER
}

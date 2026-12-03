/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.daanse.sql.jdbc.api;

import java.util.Objects;
import java.util.function.Predicate;

/**
 * Which schemas a snapshot reads. It is asked about each schema before anything of it is read, by
 * the name the snapshot gives the schema: the schema's own name, or for a database without schemas
 * (MySQL, MariaDB) the name of the catalog that stands in for it. With the name comes whether the
 * database keeps the schema for itself ({@link MetadataProvider#getSystemSchemas}), so that a filter
 * can leave those out without knowing them.
 *
 * @see SnapshotBuilder#createMetaInfo(java.sql.Connection, MetadataProvider, boolean, SchemaFilter)
 */
@FunctionalInterface
public interface SchemaFilter {

    /** Reads every schema. */
    SchemaFilter EVERY_SCHEMA = (name, system) -> true;

    /**
     * @param name   the schema as the snapshot names it
     * @param system whether the database keeps the schema for itself
     * @return whether the schema is read
     */
    boolean reads(String name, boolean system);

    /** The schemas whose name {@code names} accepts, whether the database keeps them for itself or not. */
    static SchemaFilter byName(Predicate<String> names) {
        Objects.requireNonNull(names, "names");
        return (name, system) -> names.test(name);
    }
}

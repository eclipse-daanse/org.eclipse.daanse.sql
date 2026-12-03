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
package org.eclipse.daanse.sql.dialect.api;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.ServiceLoader;

/**
 * Outside OSGi, where the factories are no services: each database module lists its factory for
 * {@link ServiceLoader}, which loads through the context class loader of the calling thread. The
 * factories claim disjoint product names, so their order does not matter.
 */
public final class DialectFactories {

    private DialectFactories() {
    }

    /**
     * {@return the factory, empty where none on the class path serves the product}
     *
     * @param databaseProductName as {@code DatabaseMetaData.getDatabaseProductName()} reports it
     */
    public static Optional<DialectFactory> forProductName(String databaseProductName) {
        return ServiceLoader.load(DialectFactory.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(factory -> factory.supports(databaseProductName))
                .findFirst();
    }

    /**
     * {@return the factory, empty where none on the class path serves the database}
     *
     * @param connection whose metadata name the product
     * @throws SQLException when the metadata cannot be read
     */
    public static Optional<DialectFactory> forConnection(Connection connection) throws SQLException {
        return forProductName(connection.getMetaData().getDatabaseProductName());
    }
}

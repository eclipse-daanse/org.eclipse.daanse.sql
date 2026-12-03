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

import java.sql.DatabaseMetaData;
import java.sql.JDBCType;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The JDBC types of the type codes a driver reports in its metadata, the {@code DATA_TYPE} of
 * {@code getTypeInfo}, {@code getColumns}, {@code getProcedureColumns} and the like, for one reading
 * of a database. A code of {@link java.sql.Types} is its JDBC type. Any other the
 * {@link MetadataProvider} of the reading is asked for ({@link MetadataProvider#jdbcTypeOf}): a driver
 * may report codes of its own, which only the provider of its product knows. A code without a JDBC
 * type of its own, as that of an Oracle interval, is {@link JDBCType#OTHER}, and so is a code nobody
 * knows. Only the latter is logged: at WARN once for each code and type name of the reading, and at
 * DEBUG for each column or parameter that has it.
 *
 * <p>
 * One instance serves one reading, by one thread.
 */
public final class JdbcTypeCodes {

    private static final Logger LOGGER = LoggerFactory.getLogger(JdbcTypeCodes.class);

    private final MetadataProvider provider;
    private final String product;
    private final Set<Unknown> reported = new HashSet<>();

    private JdbcTypeCodes(MetadataProvider provider, String product) {
        this.provider = Objects.requireNonNull(provider, "provider");
        this.product = product;
    }

    /**
     * The codes of {@link java.sql.Types} and those {@code provider} knows, for a reading of a
     * database of the product {@code databaseProductName}, which a log line names.
     *
     * @param provider            the provider of the reading, {@link MetadataProvider#EMPTY} for none
     * @param databaseProductName the product, as the log names it
     * @return the codes of one reading
     */
    public static JdbcTypeCodes of(MetadataProvider provider, String databaseProductName) {
        return new JdbcTypeCodes(provider, databaseProductName);
    }

    /**
     * The codes of {@link java.sql.Types} and those {@code provider} knows, for a reading of the
     * database {@code metaData} describes.
     *
     * @param provider the provider of the reading, {@link MetadataProvider#EMPTY} for none
     * @param metaData the metadata of the database, which names its product
     * @return the codes of one reading
     */
    public static JdbcTypeCodes forDatabase(MetadataProvider provider, DatabaseMetaData metaData) {
        String product;
        try {
            product = metaData.getDatabaseProductName();
        } catch (SQLException e) {
            LOGGER.debug("The product of the database is not known: {}", e.getMessage());
            product = null;
        }
        return of(provider, product);
    }

    /**
     * The JDBC type of {@code code}: that of {@link java.sql.Types}, else as the provider knows it;
     * empty for a code neither knows. The provider is asked only for a code outside
     * {@link java.sql.Types}, so that it cannot change the meaning of a standard one.
     *
     * @param code a type code the driver reports
     * @return its JDBC type; empty for a code nobody knows
     */
    public Optional<JDBCType> find(int code) {
        try {
            return Optional.of(JDBCType.valueOf(code));
        } catch (IllegalArgumentException e) {
            return provider.jdbcTypeOf(code);
        }
    }

    /**
     * {@link #jdbcType(int, String, String, String)} for a type of the type catalog.
     *
     * @param code     a type code the driver reports
     * @param typeName the name the driver gives the type
     * @return its JDBC type, {@link JDBCType#OTHER} for a code nobody knows
     */
    public JDBCType jdbcType(int code, String typeName) {
        return jdbcType(code, typeName, null, null);
    }

    /**
     * The JDBC type of {@code code}, which the driver reports for the type it names {@code typeName};
     * {@link JDBCType#OTHER} for a code nobody knows.
     *
     * @param code     a type code the driver reports
     * @param typeName the name the driver gives the type
     * @param owner    the table, routine or schema of the element that has the type, for the DEBUG line
     * @param name     the column, parameter or type that has it; {@code null} for a type of the catalog
     * @return its JDBC type, {@link JDBCType#OTHER} for a code nobody knows
     */
    public JDBCType jdbcType(int code, String typeName, String owner, String name) {
        Optional<JDBCType> type = find(code);
        if (type.isPresent()) {
            return type.get();
        }
        if (LOGGER.isWarnEnabled() && reported.add(new Unknown(code, typeName))) {
            LOGGER.warn("Unknown JDBC type code {} ({}) of {}: read as OTHER", code, typeName, product);
        }
        if (name != null) {
            LOGGER.debug("Unknown JDBC type code {} ({}) of {} at {}.{}: read as OTHER", code, typeName, product,
                    owner, name);
        }
        return JDBCType.OTHER;
    }

    private record Unknown(int code, String typeName) {
    }
}

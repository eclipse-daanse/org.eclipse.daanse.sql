/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.daanse.sql.dialect.db.common.metadata;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashSet;
import java.util.Set;

/** The schemas a database keeps for itself, as a provider's query names them. */
public final class SystemSchemas {

    private SystemSchemas() {
    }

    /**
     * {@return the names in the first column of {@code sql}, which takes no parameter}
     *
     * @param connection the connection to query
     * @param sql        the query
     * @throws SQLException when the query fails
     */
    public static Set<String> read(Connection connection, String sql) throws SQLException {
        Set<String> names = new LinkedHashSet<>();
        try (PreparedStatement ps = connection.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                names.add(rs.getString(1));
            }
        }
        return Set.copyOf(names);
    }
}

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
package org.eclipse.daanse.sql.jdbc.extract.into.parquet;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/** Loads Parquet files of an extract into DuckDB, which reads them in parallel. */
public final class DuckDbLoad {

    private DuckDbLoad() {
    }

    /**
     * Replaces table {@code table} of the DuckDB behind {@code duck} with the rows of {@code files} and gives its row
     * count.
     */
    public static long replace(Connection duck, String table, List<Path> files) throws SQLException {
        if (files.isEmpty()) {
            throw new IllegalArgumentException("no files for " + table);
        }
        String quoted = "\"" + table.replace("\"", "\"\"") + "\"";
        StringBuilder sql = new StringBuilder("CREATE OR REPLACE TABLE ").append(quoted)
                .append(" AS SELECT * FROM read_parquet([");
        for (int i = 0; i < files.size(); i++) {
            sql.append(i == 0 ? "'" : ", '").append(files.get(i).toAbsolutePath().toString().replace("'", "''"))
                    .append('\'');
        }
        sql.append("])");
        try (Statement s = duck.createStatement()) {
            s.execute(sql.toString());
            try (ResultSet rs = s.executeQuery("SELECT count(*) FROM " + quoted)) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }
}

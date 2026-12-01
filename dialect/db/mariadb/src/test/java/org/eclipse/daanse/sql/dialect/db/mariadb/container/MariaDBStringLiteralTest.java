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
 *   SmartCity Jena, Stefan Bischof - initial
 */
package org.eclipse.daanse.sql.dialect.db.mariadb.container;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import org.eclipse.daanse.sql.dialect.api.Dialect;
import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.db.mariadb.MariaDBDialect;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.testcontainers.containers.MariaDBContainer;

/**
 * Every value the dialect writes as a string literal is read back by the server as exactly
 * that one literal: a quote or a backslash of the value can end no string and start no SQL.
 */
@EnabledIfSystemProperty(named = "integration.docker", matches = "true")
class MariaDBStringLiteralTest {

    static final List<String> VALUES = List.of("a\\", "it's", "a\\' or 1=1 --", "\\\\", "'", "''", "%\\_",
            "a\\nb", "tab\there", "x'' or ''1''=''1", "\\'", "' union select 1 -- ", "\u00fcn\u00ef\u00e7\u00f6d\u00e9");

    @Test
    void eachValueIsReadBackAsOneLiteral() throws Exception {
        try (MariaDBContainer<?> db = new MariaDBContainer<>("mariadb:11.4")) {
            db.start();
            try (Connection c = db.createConnection(""); Statement st = c.createStatement()) {
                Dialect dialect = new MariaDBDialect(DialectInitData.fromConnection(c));
                assertThat(dialect.backslashEscapesInStringLiterals()).isTrue();
                for (String value : VALUES) {
                    assertThat(readBack(st, dialect, value)).isEqualTo(value);
                }
                // a server that reads a backslash as an ordinary character reads more backslashes,
                // and still one literal
                st.execute("SET SESSION sql_mode = CONCAT(@@sql_mode, ',NO_BACKSLASH_ESCAPES')");
                for (String value : VALUES) {
                    assertThat(readBack(st, dialect, value)).isEqualTo(value.replace("\\", "\\\\"));
                }
            }
        }
    }

    static String readBack(Statement st, Dialect dialect, String value) throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT ");
        dialect.quoteStringLiteral(sql, value);
        try (ResultSet rs = st.executeQuery(sql.toString())) {
            assertThat(rs.getMetaData().getColumnCount()).as(sql.toString()).isEqualTo(1);
            assertThat(rs.next()).as(sql.toString()).isTrue();
            String read = rs.getString(1);
            assertThat(rs.next()).as(sql.toString()).isFalse();
            return read;
        }
    }
}

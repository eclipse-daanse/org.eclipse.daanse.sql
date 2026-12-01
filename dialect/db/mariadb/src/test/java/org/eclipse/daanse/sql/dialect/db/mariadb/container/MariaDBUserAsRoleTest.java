/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.daanse.sql.dialect.db.mariadb.container;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.db.mariadb.MariaDBDialect;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.containers.MariaDBContainer;

/**
 * MariaDB grants a role only, one made with {@code CREATE ROLE}: a user named where a role stands is refused, unlike in
 * MySQL. The dialect is built from a live connection.
 */
@EnabledIfSystemProperty(named = "integration.docker", matches = "true")
class MariaDBUserAsRoleTest {

    @ParameterizedTest(name = "mariadb:{0}")
    @CsvSource({ "10.6", "11.4" })
    void aUserIsNoRole(String tag) throws Exception {
        try (MariaDBContainer<?> db = new MariaDBContainer<>("mariadb:" + tag).withDatabaseName("rt")
                .withUsername("rt").withPassword("rt")) {
            db.start();
            // root may create roles and users; the container's user may not
            try (Connection c = DriverManager.getConnection(db.getJdbcUrl(), "root", db.getPassword());
                    Statement st = c.createStatement()) {
                MariaDBDialect dialect = new MariaDBDialect(DialectInitData.fromConnection(c));

                assertThat(dialect.supportsUserAsRole()).as("supportsUserAsRole").isFalse();

                st.execute(dialect.createUser("rt_user", false).orElseThrow());
                st.execute(dialect.createUser("rt_other", false).orElseThrow());
                assertThatThrownBy(() -> st.execute(dialect.grantRole("rt_user", "rt_other", false)))
                        .as("a user granted like a role").isInstanceOf(SQLException.class);

                st.execute(dialect.createRole("rt_role", false).orElseThrow());
                st.execute(dialect.grantRole("rt_role", "rt_other", false));
            }
        }
    }
}

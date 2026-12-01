/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.daanse.sql.dialect.db.postgresql.container;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Optional;

import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.db.postgresql.PostgreSqlDialect;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * PostgreSQL grants a user like a role: a user is a role that may log in, and {@code GRANT "a" TO "b"} makes b hold
 * what a holds, its own privileges among it. The dialect is built from a live connection.
 */
@EnabledIfSystemProperty(named = "integration.docker", matches = "true")
class PostgreSqlUserAsRoleTest {

    private static final TableReference ITEMS = new TableReference(
            Optional.of(new SchemaReference(Optional.empty(), "public")), "items", TableReference.TYPE_TABLE);

    @ParameterizedTest(name = "postgres:{0}")
    @CsvSource({ "12-alpine", "16-alpine" })
    void aUserGrantedLikeARole(String tag) throws Exception {
        try (PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:" + tag)) {
            pg.start();
            try (Connection c = pg.createConnection(""); Statement st = c.createStatement()) {
                st.execute("CREATE TABLE items(id INT)");
                PostgreSqlDialect dialect = new PostgreSqlDialect(DialectInitData.fromConnection(c));

                assertThat(dialect.supportsUserAsRole()).as("supportsUserAsRole").isTrue();

                st.execute(dialect.createUser("rt_user", false).orElseThrow());
                st.execute(dialect.createUser("rt_other", false).orElseThrow());
                st.execute(dialect.grantTablePrivilege("SELECT", ITEMS, "rt_user", false));
                assertThat(holds(st, "rt_other")).as("before the grant").isFalse();

                st.execute(dialect.grantRole("rt_user", "rt_other", false));
                assertThat(holds(st, "rt_other")).as("the grantee holds the user's privilege").isTrue();
                assertThat(holds(st, "rt_user")).as("the user keeps its own").isTrue();

                st.execute(dialect.revokeRole("rt_user", "rt_other"));
                assertThat(holds(st, "rt_other")).as("revoked").isFalse();
            }
        }
    }

    private static boolean holds(Statement st, String role) throws SQLException {
        try (ResultSet rs = st.executeQuery("SELECT has_table_privilege('" + role + "', 'public.items', 'SELECT')")) {
            rs.next();
            return rs.getBoolean(1);
        }
    }
}

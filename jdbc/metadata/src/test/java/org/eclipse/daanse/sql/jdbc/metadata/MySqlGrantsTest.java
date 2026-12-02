/*
* Copyright (c) 2026 Contributors to the Eclipse Foundation.
*
* This program and the accompanying materials are made
* available under the terms of the Eclipse Public License 2.0
* which is available at https://www.eclipse.org/legal/epl-2.0/
*
* SPDX-License-Identifier: EPL-2.0
*/
package org.eclipse.daanse.sql.jdbc.metadata;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Whether a session holds the rights to read the whole database, from {@code SHOW GRANTS} as MySQL
 * and MariaDB answer it: MySQL writes the privileges of the active roles into the line of the
 * account, MariaDB writes a line for each active role and each role granted to it.
 */
class MySqlGrantsTest {

    private static final List<String> NEEDED = List.of("SELECT", "SHOW VIEW", "TRIGGER");

    @Test
    void theRequirementIsAGrant() {
        assertThat(MySqlGrants.onEveryObject(NEEDED)).isEqualTo("SELECT, SHOW VIEW, TRIGGER ON *.*");
        assertThat(new MySqlMetadataProvider().scopeRequirement()).isEqualTo("SELECT, SHOW VIEW, TRIGGER ON *.*");
        assertThat(new MariaDbMetadataProvider().scopeRequirement())
                .isEqualTo("SELECT, SHOW VIEW, TRIGGER, EXECUTE ON *.*");
    }

    /** MariaDB needs {@code EXECUTE} as well. */
    @Test
    void onePrivilegeMoreOnMariaDb() {
        List<String> mariaDb = List.of("SELECT", "SHOW VIEW", "TRIGGER", "EXECUTE");
        assertThat(MySqlGrants.holdsOnEveryObject(List.of("GRANT SELECT, SHOW VIEW, TRIGGER ON *.* TO `reader`@`%`"),
                mariaDb)).isFalse();
        assertThat(MySqlGrants.holdsOnEveryObject(
                List.of("GRANT SELECT, EXECUTE, SHOW VIEW, TRIGGER ON *.* TO `reader`@`%` IDENTIFIED BY PASSWORD"
                        + " '*D821809F681A40A6E379B50D0463EFAE20BDD122'"),
                mariaDb)).isTrue();
    }

    @Test
    void grantedToTheAccount() {
        assertThat(MySqlGrants.holdsOnEveryObject(List.of("GRANT SELECT, SHOW VIEW, TRIGGER ON *.* TO `reader`@`%`"),
                NEEDED)).isTrue();
    }

    @Test
    void grantedToAnActiveRoleOnMySql() {
        assertThat(MySqlGrants.holdsOnEveryObject(List.of("GRANT SELECT, SHOW VIEW, TRIGGER ON *.* TO `reader`@`%`",
                "GRANT `cat_role`@`%` TO `reader`@`%`"), NEEDED)).isTrue();
    }

    @Test
    void grantedToARoleGrantedToTheActiveRoleOnMariaDb() {
        assertThat(MySqlGrants.holdsOnEveryObject(List.of("GRANT `cat_outer` TO `reader`@`%`",
                "GRANT USAGE ON *.* TO `reader`@`%` IDENTIFIED BY PASSWORD '*D821809F681A40A6E379B50D0463EFAE20BDD122'",
                "GRANT `cat_role` TO `cat_outer`", "GRANT USAGE ON *.* TO `cat_outer`",
                "GRANT SELECT, SHOW VIEW, TRIGGER ON *.* TO `cat_role`", "SET DEFAULT ROLE `cat_outer` FOR `reader`@`%`"),
                NEEDED)).isTrue();
    }

    @Test
    void allPrivileges() {
        assertThat(MySqlGrants.holdsOnEveryObject(List.of("GRANT `r_vault` TO `root`@`localhost` WITH ADMIN OPTION",
                "GRANT ALL PRIVILEGES ON *.* TO `root`@`localhost` WITH GRANT OPTION",
                "GRANT PROXY ON ''@'%' TO `root`@`localhost` WITH GRANT OPTION"), NEEDED)).isTrue();
    }

    /** The administrator of MySQL, which names each static privilege. */
    @Test
    void everyPrivilegeNamed() {
        assertThat(MySqlGrants.holdsOnEveryObject(List.of(
                "GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, DROP, RELOAD, SHUTDOWN, PROCESS, FILE, REFERENCES, INDEX,"
                        + " ALTER, SHOW DATABASES, SUPER, CREATE TEMPORARY TABLES, LOCK TABLES, EXECUTE, REPLICATION SLAVE,"
                        + " REPLICATION CLIENT, CREATE VIEW, SHOW VIEW, CREATE ROUTINE, ALTER ROUTINE, CREATE USER, EVENT,"
                        + " TRIGGER, CREATE TABLESPACE, CREATE ROLE, DROP ROLE ON *.* TO `root`@`localhost` WITH GRANT OPTION",
                "GRANT SHOW_ROUTINE,SYSTEM_USER ON *.* TO `root`@`localhost` WITH GRANT OPTION"), NEEDED)).isTrue();
    }

    /**
     * {@code SELECT} on the grant tables alone: {@code information_schema} shows such a reader no
     * schema it holds no other right on.
     */
    @Test
    void theGrantTablesAloneAreNotEnough() {
        assertThat(MySqlGrants.holdsOnEveryObject(List.of("GRANT USAGE ON *.* TO `reader`@`%`",
                "GRANT SELECT ON `mysql`.`user` TO `reader`@`%`", "GRANT SELECT ON `mysql`.`role_edges` TO `reader`@`%`",
                "GRANT SELECT ON `mysql`.`tables_priv` TO `reader`@`%`",
                "GRANT SELECT ON `mysql`.`columns_priv` TO `reader`@`%`",
                "GRANT SELECT ON `mysql`.`procs_priv` TO `reader`@`%`"), NEEDED)).isFalse();
    }

    @Test
    void onePrivilegeMissing() {
        assertThat(MySqlGrants.holdsOnEveryObject(List.of("GRANT SELECT, SHOW VIEW ON *.* TO `reader`@`%`"), NEEDED))
                .isFalse();
        assertThat(MySqlGrants.holdsOnEveryObject(List.of("GRANT SELECT, TRIGGER ON *.* TO `reader`@`%`"), NEEDED))
                .isFalse();
        assertThat(MySqlGrants.holdsOnEveryObject(List.of("GRANT SHOW VIEW, TRIGGER ON *.* TO `reader`@`%`"), NEEDED))
                .isFalse();
    }

    @Test
    void onEverySchemaOneByOneIsNotEnough() {
        assertThat(MySqlGrants.holdsOnEveryObject(List.of("GRANT USAGE ON *.* TO `reader`@`%`",
                "GRANT SELECT, SHOW VIEW, TRIGGER ON `shop`.* TO `reader`@`%`"), NEEDED)).isFalse();
    }

    /** A role granted but not active in the session: {@code SHOW GRANTS} names it, not its privileges. */
    @Test
    void anInactiveRole() {
        assertThat(MySqlGrants.holdsOnEveryObject(List.of("GRANT USAGE ON *.* TO `reader`@`%`",
                "GRANT `cat_role`@`%` TO `reader`@`%`"), NEEDED)).isFalse();
    }

    @Test
    void aPartialRevoke() {
        assertThat(MySqlGrants.holdsOnEveryObject(List.of("GRANT SELECT, SHOW VIEW, TRIGGER ON *.* TO `reader`@`%`",
                "REVOKE TRIGGER ON `vault`.* FROM `reader`@`%`"), NEEDED)).isFalse();
    }
}

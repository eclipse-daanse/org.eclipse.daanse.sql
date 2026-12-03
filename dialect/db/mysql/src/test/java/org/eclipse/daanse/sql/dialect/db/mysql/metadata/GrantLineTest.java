/*
* Copyright (c) 2026 Contributors to the Eclipse Foundation.
*
* This program and the accompanying materials are made
* available under the terms of the Eclipse Public License 2.0
* which is available at https://www.eclipse.org/legal/epl-2.0/
*
* SPDX-License-Identifier: EPL-2.0
*/
package org.eclipse.daanse.sql.dialect.db.mysql.metadata;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.eclipse.daanse.sql.dialect.db.mysql.metadata.GrantLine.Grant;
import org.eclipse.daanse.sql.dialect.db.mysql.metadata.GrantLine.Kind;
import org.eclipse.daanse.sql.dialect.db.mysql.metadata.GrantLine.Privilege;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

/** The lines of {@code SHOW GRANTS} as MySQL and MariaDB write them, read and passed over. */
class GrantLineTest {

    @Test
    void aGrantOnATableWithAColumnListOfOnePrivilege() {
        assertThat(GrantLine.parse("GRANT SELECT, UPDATE (`qty`) ON `shop`.`orders` TO `clerk`@`%`"))
                .contains(new Grant(Kind.TABLE, "shop", "orders",
                        List.of(new Privilege("SELECT", List.of()), new Privilege("UPDATE", List.of("qty"))), "clerk",
                        false));
    }

    @Test
    void aGrantToARoleThatMayBeGrantedOn() {
        assertThat(GrantLine.parse(
                "GRANT SELECT, INSERT (`qty`, `id`), UPDATE (`qty`) ON `shop`.`orders` TO `r_tmp` WITH GRANT OPTION"))
                .contains(new Grant(Kind.TABLE, "shop", "orders",
                        List.of(new Privilege("SELECT", List.of()), new Privilege("INSERT", List.of("qty", "id")),
                                new Privilege("UPDATE", List.of("qty"))),
                        "r_tmp", true));
    }

    @Test
    void aGrantOnAFunctionAndOnAProcedure() {
        assertThat(GrantLine.parse("GRANT EXECUTE ON FUNCTION `stock`.`f` TO `r_reader`"))
                .contains(new Grant(Kind.FUNCTION, "stock", "f", List.of(new Privilege("EXECUTE", List.of())),
                        "r_reader", false));
        assertThat(GrantLine.parse("GRANT EXECUTE, ALTER ROUTINE ON PROCEDURE `stock`.`p` TO `clerk`@`%`"))
                .contains(new Grant(Kind.PROCEDURE, "stock", "p",
                        List.of(new Privilege("EXECUTE", List.of()), new Privilege("ALTER ROUTINE", List.of())),
                        "clerk", false));
    }

    /** A name may hold a comma, a blank, a parenthesis and a backquote, which is doubled. */
    @Test
    void quotedNamesAreReadWhole() {
        assertThat(GrantLine.parse("GRANT SELECT (`a,b`, `c``d`, `e (f)`) ON `my``db`.`t 1` TO `u``1`@`h`"))
                .contains(new Grant(Kind.TABLE, "my`db", "t 1",
                        List.of(new Privilege("SELECT", List.of("a,b", "c`d", "e (f)"))), "u`1", false));
    }

    @ParameterizedTest
    @ValueSource(strings = { "GRANT USAGE ON *.* TO `clerk`@`%`",
            "GRANT USAGE ON *.* TO `clerk`@`%` IDENTIFIED BY PASSWORD '*0C8C0043343D2CE6DAB20046FF291841A468C3D5'",
            "GRANT SELECT ON `shop`.* TO `r_tmp`", "GRANT `r_reader`@`%` TO `clerk`@`%`",
            "GRANT `r_reader` TO `clerk`@`%`", "SET DEFAULT ROLE `r_reader` FOR `clerk`@`%`",
            "GRANT PROXY ON ''@'' TO 'root'@'%' WITH GRANT OPTION", "GRANT select ON `shop`.`orders` TO `clerk`",
            "GRANT SELECT (qty) ON `shop`.`orders` TO `clerk`", "" })
    void everyOtherLineIsNoGrant(String line) {
        assertThat(GrantLine.parse(line)).isEmpty();
    }

    @Test
    void noLineIsNoGrant() {
        assertThat(GrantLine.parse(null)).isEmpty();
    }

    /** MySQL's static privileges in one line, its dynamic ones in another, MariaDB's with a password. */
    @Test
    void thePrivilegesOnEveryObject() {
        assertThat(GrantLine.onEveryObject("GRANT SELECT, SHOW VIEW, TRIGGER ON *.* TO `catalog_reader`@`%`"))
                .containsExactly("SELECT", "SHOW VIEW", "TRIGGER");
        assertThat(GrantLine.onEveryObject("GRANT SHOW_ROUTINE,XA_RECOVER_ADMIN ON *.* TO `root`@`localhost`"))
                .containsExactly("SHOW_ROUTINE", "XA_RECOVER_ADMIN");
        assertThat(GrantLine.onEveryObject("GRANT SELECT, SHOW VIEW, TRIGGER ON *.* TO `cat_role`"))
                .containsExactly("SELECT", "SHOW VIEW", "TRIGGER");
        assertThat(GrantLine.onEveryObject("GRANT ALL PRIVILEGES ON *.* TO `root`@`localhost` IDENTIFIED BY PASSWORD"
                + " '*81F5E21E35407D884A6CD4A731AEBFB6AF209E1B' WITH GRANT OPTION")).containsExactly("ALL");
        assertThat(GrantLine.onEveryObject("GRANT USAGE ON *.* TO `clerk`@`%`")).containsExactly("USAGE");
    }

    @ParameterizedTest
    @ValueSource(strings = { "GRANT SELECT ON `shop`.* TO `r_tmp`", "GRANT SELECT ON `mysql`.`user` TO `clerk`@`%`",
            "GRANT `cat_role`@`%` TO `clerk`@`%`", "GRANT `cat_role` TO `clerk`@`%`",
            "GRANT PROXY ON ''@'' TO 'root'@'%' WITH GRANT OPTION", "SET DEFAULT ROLE `cat_role` FOR `clerk`@`%`",
            "REVOKE TRIGGER ON `vault`.* FROM `clerk`@`%`", "GRANT select ON *.* TO `clerk`", "" })
    void noOtherLineGrantsOnEveryObject(String line) {
        assertThat(GrantLine.onEveryObject(line)).isEmpty();
    }

    /** MySQL's partial revoke, where {@code partial_revokes} is on. */
    @Test
    void thePrivilegesARevokeTakesBack() {
        assertThat(GrantLine.revoked("REVOKE TRIGGER ON `vault`.* FROM `catalog_reader`@`%`"))
                .containsExactly("TRIGGER");
        assertThat(GrantLine.revoked("REVOKE SELECT, SHOW VIEW ON `mysql`.* FROM `catalog_reader`@`%`"))
                .containsExactly("SELECT", "SHOW VIEW");
        assertThat(GrantLine.revoked("GRANT SELECT, SHOW VIEW, TRIGGER ON *.* TO `catalog_reader`@`%`")).isEmpty();
        assertThat(GrantLine.revoked(null)).isEmpty();
    }
}

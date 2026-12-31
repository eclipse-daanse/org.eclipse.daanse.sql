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
package org.eclipse.daanse.sql.dialect.db.mysql;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.eclipse.daanse.sql.dialect.api.generator.ConsistentReadGenerator.Sharing;
import org.eclipse.daanse.sql.model.schema.SchemaReference;
import org.eclipse.daanse.sql.model.schema.TableReference;
import org.junit.jupiter.api.Test;

class MySqlConsistentReadTest {

    private final MySqlDialect dialect = new MySqlDialect();

    @Test
    void theMomentIsATransactionWithItsSnapshotOnOneConnection() {
        var moment = dialect.consistentReadGenerator();

        assertThat(moment.sharing()).isEqualTo(Sharing.ONE_CONNECTION);
        assertThat(moment.begin()).containsExactly("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ",
                "START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
        assertThat(moment.momentQuery()).isEmpty();
    }

    @Test
    void theEstimateComesFromTheInformationSchema() {
        var statistics = dialect.tableStatisticsGenerator();

        assertThat(statistics.estimateQuery(new TableReference("sales"))).hasValue(
                "SELECT table_rows, data_length FROM information_schema.tables WHERE table_schema = DATABASE() "
                        + "AND table_name = 'sales'");
        assertThat(statistics.estimateQuery(new TableReference(Optional.of(new SchemaReference("shop")), "o'clock")))
                .hasValue("SELECT table_rows, data_length FROM information_schema.tables WHERE table_schema = 'shop' "
                        + "AND table_name = 'o''clock'");
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
    }

    /** A statement of the driver named {@code driver}, which records the fetch sizes it is given. */
    private static Statement statement(String driver, List<Object> fetchSizes) {
        DatabaseMetaData md = proxy(DatabaseMetaData.class,
                (p, m, a) -> m.getName().equals("getDriverName") ? driver : null);
        Connection connection = proxy(Connection.class, (p, m, a) -> m.getName().equals("getMetaData") ? md : null);
        return proxy(Statement.class, (p, m, a) -> switch (m.getName()) {
        case "getConnection" -> connection;
        case "setFetchSize" -> {
            fetchSizes.add(a[0]);
            yield null;
        }
        default -> null;
        });
    }

    /** The MySQL driver streams a read row by row; the MariaDB driver keeps the fetch size it was given. */
    @Test
    void onlyTheMySqlDriverIsAskedToStream() throws Exception {
        var split = dialect.readSplitGenerator();
        List<Object> fetchSizes = new ArrayList<>();

        split.prepareRead(statement("MySQL Connector/J", fetchSizes), "SELECT 1");
        assertThat(fetchSizes).as("the MySQL driver").containsExactly(Integer.MIN_VALUE);

        split.prepareRead(statement("MariaDB Connector/J", fetchSizes), "SELECT 1");
        assertThat(fetchSizes).as("the MariaDB driver").containsExactly(Integer.MIN_VALUE);
    }
}

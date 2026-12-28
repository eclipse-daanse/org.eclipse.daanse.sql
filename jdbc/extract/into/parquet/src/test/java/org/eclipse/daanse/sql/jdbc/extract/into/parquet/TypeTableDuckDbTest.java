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

import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.daanse.sql.jdbc.extract.into.parquet.TypeTable.of;

import java.nio.file.Path;
import java.sql.Connection;
import java.time.Duration;
import java.util.List;

import javax.sql.DataSource;

import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.dialect.db.duckdb.DuckDbDialect;
import org.eclipse.daanse.sql.jdbc.consistent.TestDataSources;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Every DuckDB type through the extract into Parquet and back; types without a kind of their own become text. */
class TypeTableDuckDbTest {

    @TempDir
    Path dir;

    @Test
    void everyTypeKeepsItsValue() throws Exception {
        DataSource ds = TestDataSources.url("jdbc:duckdb:" + dir.resolve("types.duckdb"), null, null);
        DuckDbDialect dialect;
        try (Connection c = ds.getConnection()) {
            dialect = new DuckDbDialect(DialectInitData.fromConnection(c));
        }
        List<String> differences = TypeTable.check(ds, dialect, "types", "types", List.of(
                of("c_tinyint", "TINYINT", "7", "INTEGER", "7"),
                of("c_smallint", "SMALLINT", "-7", "INTEGER", "-7"),
                of("c_integer", "INTEGER", "42", "INTEGER", "42"),
                of("c_bigint", "BIGINT", "9007199254740993", "BIGINT", "9007199254740993"),
                of("c_hugeint", "HUGEINT", "170141183460469231731687303715884105727", "VARCHAR",
                        "170141183460469231731687303715884105727"),
                of("c_utinyint", "UTINYINT", "255", "INTEGER", "255"),
                of("c_usmallint", "USMALLINT", "65535", "INTEGER", "65535"),
                of("c_uinteger", "UINTEGER", "4294967295", "BIGINT", "4294967295"),
                of("c_ubigint", "UBIGINT", "18446744073709551615", "VARCHAR", "18446744073709551615"),
                of("c_decimal", "DECIMAL(10,2)", "12.34", "DECIMAL(10,2)", "12.34"),
                of("c_decimal_wide", "DECIMAL(38,10)", "1234567890123456789012345678.0123456789", "DECIMAL(38,10)",
                        "1234567890123456789012345678.0123456789"),
                of("c_float", "FLOAT", "1.5", "FLOAT", "1.5"),
                of("c_double", "DOUBLE", "2.25", "DOUBLE", "2.25"),
                of("c_boolean", "BOOLEAN", "true", "BOOLEAN", "true"),
                of("c_date", "DATE", "DATE '2026-11-28'", "DATE", "2026-11-28"),
                of("c_time", "TIME", "TIME '10:15:30.123456'", "TIME", "10:15:30.123456"),
                of("c_timestamp", "TIMESTAMP", "TIMESTAMP '2026-11-28 10:15:30.123456'", "TIMESTAMP",
                        "2026-11-28 10:15:30.123456"),
                of("c_timestamptz", "TIMESTAMPTZ", "TIMESTAMPTZ '2026-11-28 10:15:30.123456+02'",
                        "TIMESTAMP WITH TIME ZONE", "2026-11-28 08:15:30.123456+00"),
                of("c_varchar", "VARCHAR", "'Grüße, \"quoted\"'", "VARCHAR", "Grüße, \"quoted\""),
                of("c_blob", "BLOB", "'\\x01\\x02\\xFF'::BLOB", "BLOB", "\\x01\\x02\\xFF"),
                of("c_uuid", "UUID", "'a0eebc99-9c0b-4ef8-bb6d-6bb9bd380a11'", "VARCHAR",
                        "a0eebc99-9c0b-4ef8-bb6d-6bb9bd380a11"),
                of("c_list", "INTEGER[]", "[1, 2, 3]", "VARCHAR", "[1, 2, 3]"),
                of("c_interval", "INTERVAL", "INTERVAL 1 DAY", "VARCHAR", "1 day")), dir.resolve("out"), Duration.ZERO);

        assertThat(differences).as("columns that changed on the way").isEmpty();
    }
}

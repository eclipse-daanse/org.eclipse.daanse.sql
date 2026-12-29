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
import org.eclipse.daanse.sql.dialect.db.postgresql.PostgreSqlDialect;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Every common PostgreSQL type through the extract into Parquet and back; a timestamp with zone stays a point in
 * time, types without a kind of their own (uuid, json, arrays, intervals, bit strings) become their text.
 */
@EnabledIfSystemProperty(named = "integration.docker", matches = "true")
class TypeTablePostgreSqlTest {

    @TempDir
    Path dir;

    @Test
    void everyTypeKeepsItsValue() throws Exception {
        try (PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine")) {
            pg.start();
            DataSource ds = TestDataSources.url(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            PostgreSqlDialect dialect;
            try (Connection c = ds.getConnection()) {
                dialect = new PostgreSqlDialect(DialectInitData.fromConnection(c));
            }
            List<TypeTable.Case> cases = List.of(
                    of("c_smallint", "smallint", "7", "INTEGER", "7"),
                    of("c_integer", "integer", "-42", "INTEGER", "-42"),
                    of("c_bigint", "bigint", "9007199254740993", "BIGINT", "9007199254740993"),
                    of("c_numeric", "numeric(10,2)", "12.34", "DECIMAL(10,2)", "12.34"),
                    of("c_numeric_free", "numeric", "123456789012345678901234567890.123456789", "VARCHAR",
                            "123456789012345678901234567890.123456789"),
                    of("c_real", "real", "1.5", "FLOAT", "1.5"),
                    of("c_double", "double precision", "2.25", "DOUBLE", "2.25"),
                    of("c_boolean", "boolean", "true", "BOOLEAN", "true"),
                    of("c_date", "date", "DATE '2026-11-28'", "DATE", "2026-11-28"),
                    of("c_time", "time", "TIME '10:15:30.123456'", "TIME", "10:15:30.123456"),
                    of("c_timetz", "timetz", "TIME WITH TIME ZONE '10:15:30+02'", "VARCHAR", "10:15:30+02"),
                    of("c_timestamp", "timestamp", "TIMESTAMP '2026-11-28 10:15:30.123456'", "TIMESTAMP",
                            "2026-11-28 10:15:30.123456"),
                    of("c_timestamptz", "timestamptz", "TIMESTAMPTZ '2026-11-28 10:15:30.123456+02'",
                            "TIMESTAMP WITH TIME ZONE", "2026-11-28 08:15:30.123456+00"),
                    of("c_text", "text", "'Grüße, \"quoted\"'", "VARCHAR", "Grüße, \"quoted\""),
                    of("c_char", "char(3)", "'ab'", "VARCHAR", "ab "),
                    of("c_bytea", "bytea", "'\\x0102ff'::bytea", "BLOB", "\\x01\\x02\\xFF"),
                    of("c_uuid", "uuid", "'a0eebc99-9c0b-4ef8-bb6d-6bb9bd380a11'", "VARCHAR",
                            "a0eebc99-9c0b-4ef8-bb6d-6bb9bd380a11"),
                    of("c_jsonb", "jsonb", "'{\"a\": [1, 2]}'", "VARCHAR", "{\"a\": [1, 2]}"),
                    of("c_array", "integer[]", "ARRAY[1, 2, 3]", "VARCHAR", "{1,2,3}"),
                    of("c_interval", "interval", "INTERVAL '1 day 2 hours'", "VARCHAR", "1 day 02:00:00"),
                    of("c_bit", "bit(4)", "B'1010'", "VARCHAR", "1010"),
                    of("c_money", "money", "12.34", "DOUBLE", "12.34"));
            List<String> differences = TypeTable.check(ds, dialect, "types", "types", cases, dir, Duration.ZERO);

            assertThat(differences).as("columns that changed on the way, read in the text format").isEmpty();

            // without the time with its zone and the array, the read asks for the binary result format
            List<TypeTable.Case> binary = cases.stream()
                    .filter(k -> !k.column().equals("c_timetz") && !k.column().equals("c_array")).toList();
            List<String> binaryDifferences = TypeTable.check(ds, dialect, "types_binary", "types_binary", binary,
                    dir.resolve("binary"), Duration.ZERO);

            assertThat(binaryDifferences).as("columns that changed on the way, read in the binary format").isEmpty();
        }
    }
}

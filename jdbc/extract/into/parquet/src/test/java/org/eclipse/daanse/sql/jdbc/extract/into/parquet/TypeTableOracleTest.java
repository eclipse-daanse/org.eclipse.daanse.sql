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
import org.eclipse.daanse.sql.dialect.db.oracle.OracleDialect;
import org.eclipse.daanse.sql.jdbc.consistent.TestDataSources;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.oracle.OracleContainer;

/**
 * Every common Oracle type through the extract into Parquet and back: a number without precision keeps its digits as
 * text, a date is a timestamp, both zoned timestamps stay points in time, large objects are read whole.
 */
@EnabledIfSystemProperty(named = "integration.docker", matches = "true")
class TypeTableOracleTest {

    @TempDir
    Path dir;

    @Test
    void everyTypeKeepsItsValue() throws Exception {
        try (OracleContainer ora = new OracleContainer("gvenzl/oracle-free:23-slim-faststart")
                .withStartupTimeout(Duration.ofMinutes(5))) {
            ora.start();
            DataSource ds = TestDataSources.url(ora.getJdbcUrl(), ora.getUsername(), ora.getPassword());
            OracleDialect dialect;
            try (Connection c = ds.getConnection()) {
                dialect = new OracleDialect(DialectInitData.fromConnection(c));
            }
            List<TypeTable.Case> cases = List.of(
                    of("c_number", "NUMBER(10,2)", "12.34", "DECIMAL(10,2)", "12.34"),
                    of("c_number_free", "NUMBER", "123456789012345678901234567890.123456789", "VARCHAR",
                            "123456789012345678901234567890.123456789"),
                    of("c_number_19", "NUMBER(19)", "9007199254740993", "DECIMAL(19,0)", "9007199254740993"),
                    of("c_binary_double", "BINARY_DOUBLE", "2.25d", "DOUBLE", "2.25"),
                    of("c_binary_float", "BINARY_FLOAT", "1.5f", "FLOAT", "1.5"),
                    // a FLOAT is a NUMBER of 126 binary digits, more than a Parquet decimal holds: text keeps them all
                    of("c_float", "FLOAT", "2.5", "VARCHAR", "2.5"),
                    of("c_boolean", "BOOLEAN", "TRUE", "BOOLEAN", "true"),
                    of("c_date", "DATE", "DATE '2026-11-28'", "TIMESTAMP", "2026-11-28 00:00:00"),
                    of("c_timestamp", "TIMESTAMP(6)", "TIMESTAMP '2026-11-28 10:15:30.123456'", "TIMESTAMP",
                            "2026-11-28 10:15:30.123456"),
                    of("c_timestamp_tz", "TIMESTAMP(6) WITH TIME ZONE", "TIMESTAMP '2026-11-28 10:15:30.123456 +02:00'",
                            "TIMESTAMP WITH TIME ZONE", "2026-11-28 08:15:30.123456+00"),
                    of("c_timestamp_ltz", "TIMESTAMP(6) WITH LOCAL TIME ZONE",
                            "FROM_TZ(TIMESTAMP '2026-11-28 10:15:30.123456', '+02:00')", "TIMESTAMP WITH TIME ZONE",
                            "2026-11-28 08:15:30.123456+00"),
                    of("c_varchar", "VARCHAR2(40)", "'Grüße, \"quoted\"'", "VARCHAR", "Grüße, \"quoted\""),
                    of("c_nvarchar", "NVARCHAR2(40)", "N'Grüße'", "VARCHAR", "Grüße"),
                    of("c_char", "CHAR(3)", "'ab'", "VARCHAR", "ab "),
                    of("c_clob", "CLOB", "TO_CLOB('a long text')", "VARCHAR", "a long text"),
                    of("c_blob", "BLOB", "HEXTORAW('0102FF')", "BLOB", "\\x01\\x02\\xFF"),
                    of("c_raw", "RAW(4)", "HEXTORAW('0102FF')", "BLOB", "\\x01\\x02\\xFF"));
            // the moment comes from the clock: a change number taken right after the table was created can fall
            // before its creation (ORA-01466)
            List<String> differences = TypeTable.check(ds, dialect, "types", "TYPES", cases, dir, Duration.ofSeconds(5));

            assertThat(differences).as("columns that changed on the way").isEmpty();
        }
    }
}

/*
 * Copyright (c) 2002-2017 Hitachi Vantara..  All rights reserved.
 *
 * For more information please visit the Project: Hitachi Vantara - Mondrian
 *
 * ---- All changes after Fork in 2023 ------------------------
 *
 * Project: Eclipse daanse
 *
 * Copyright (c) 2023 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors after Fork in 2023:
 *   SmartCity Jena - initial adapt parts of Syntax.class
 *   Stefan Bischof (bipolis.org) - initial
 */
package org.eclipse.daanse.sql.dialect.db.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.JDBCType;
import java.util.OptionalInt;

import org.eclipse.daanse.sql.dialect.api.DialectInitData;
import org.eclipse.daanse.sql.model.schema.ColumnMetaData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class OracleDialectTest {
    private Connection connection = mock(Connection.class);
    private DatabaseMetaData metaData = mock(DatabaseMetaData.class);
    private OracleDialect dialect;

    @BeforeEach
    public void setUp() throws Exception {
        when(connection.getMetaData()).thenReturn(metaData);
        when(metaData.getDatabaseProductName()).thenReturn("ORACLE");
        dialect = new OracleDialect(DialectInitData.fromConnection(connection));
    }

    /** Oracle has no VARBINARY: a binary of a length is RAW, one without a length or beyond 2000 bytes a BLOB. */
    @Test
    void aBinaryColumnIsRawOrABlob() {
        assertEquals("RAW(100)", dialect.binaryTypeName(OptionalInt.of(100)));
        assertEquals("BLOB", dialect.binaryTypeName(OptionalInt.empty()));
        assertEquals("BLOB", dialect.binaryTypeName(OptionalInt.of(100_000)));
    }

    /** Oracle counts a VARCHAR2 in bytes by default: a text column says it counts characters. */
    @Test
    void aTextColumnCountsCharacters() {
        assertEquals("VARCHAR2(400 CHAR)", dialect.nativeType(text(JDBCType.NVARCHAR, 400)));
        assertEquals("VARCHAR2(255 CHAR)", dialect.nativeType(text(JDBCType.VARCHAR, -1)));
        assertEquals("CLOB", dialect.nativeType(text(JDBCType.VARCHAR, 8_000)));
        assertEquals("CHAR(3 CHAR)", dialect.nativeType(text(JDBCType.CHAR, 3)));
    }

    /**
     * A timestamp with time zone keeps Oracle's spelling, with or without LOCAL, which JDBC does not tell apart; any
     * other spelling is Oracle's TIMESTAMP WITH TIME ZONE.
     */
    @Test
    void aTimestampWithTimeZoneKeepsItsZone() {
        assertEquals("TIMESTAMP(6) WITH TIME ZONE", dialect.nativeType(zoned("TIMESTAMP(6) WITH TIME ZONE", 6)));
        assertEquals("TIMESTAMP(3) WITH LOCAL TIME ZONE",
                dialect.nativeType(zoned("TIMESTAMP(3) WITH LOCAL TIME ZONE", 3)));
        assertEquals("TIMESTAMP(7) WITH TIME ZONE", dialect.nativeType(zoned("datetimeoffset", 7)));
        assertEquals("TIMESTAMP WITH TIME ZONE", dialect.nativeType(zoned("TIMESTAMP WITH TIMEZONE", -1)));
    }

    private static ColumnMetaData zoned(String typeName, int fraction) {
        ColumnMetaData meta = Mockito
                .mock(ColumnMetaData.class);
        when(meta.dataType()).thenReturn(JDBCType.TIMESTAMP_WITH_TIMEZONE);
        when(meta.typeName()).thenReturn(typeName);
        when(meta.decimalDigits())
                .thenReturn(fraction < 0 ? OptionalInt.empty() : OptionalInt.of(fraction));
        return meta;
    }

    private static ColumnMetaData text(JDBCType type, int size) {
        ColumnMetaData meta = Mockito
                .mock(ColumnMetaData.class);
        when(meta.dataType()).thenReturn(type);
        when(meta.columnSize()).thenReturn(size < 0 ? OptionalInt.empty() : OptionalInt.of(size));
        return meta;
    }

    /** Oracle reads ANSI joins; comma joins were the inherited default, not an Oracle limit. */
    @Test
    void anInnerJoinIsWrittenWithJoinOn() {
        assertTrue(dialect.allowsJoinOn());
    }

    @Test
    void testAllowsRegularExpressionInWhereClause() {
        assertTrue(dialect.allowsRegularExpressionInWhereClause());
    }

    @Test
    void testGenerateRegularExpression_InvalidRegex() throws Exception {
        assertTrue(dialect.regexGenerator().generateRegularExpression("table.column", "(a").isEmpty(),
                "Invalid regex should be ignored");
    }

    @Test
    void testGenerateRegularExpression_CaseInsensitive() throws Exception {
        String sql = dialect.regexGenerator().generateRegularExpression("table.column", "(?i)|(?u).*a.*").get()
                .toString();
        assertEquals("table.column IS NOT NULL AND REGEXP_LIKE(table.column, '^(.*a.*)$', 'i')", sql);
    }

    @Test
    void testGenerateRegularExpression_MultilineFlag() throws Exception {
        assertTrue(dialect.regexGenerator().generateRegularExpression("table.column", "(?m).*a.*").isEmpty(),
                "under (?m) Oracle's ^/$ anchor per line, not per value - no correct rendering");
    }

    @Test
    void testGenerateRegularExpression_CaseSensitive() throws Exception {
        String sql = dialect.regexGenerator().generateRegularExpression("table.column", ".*a.*").get().toString();
        assertEquals("table.column IS NOT NULL AND REGEXP_LIKE(table.column, '^(.*a.*)$', '')", sql);
    }
}
//End OracleDialectTest.java

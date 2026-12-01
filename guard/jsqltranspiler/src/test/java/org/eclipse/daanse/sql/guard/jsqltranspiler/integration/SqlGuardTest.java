/*
 * Copyright (c) 2024 Contributors to the Eclipse Foundation.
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

package org.eclipse.daanse.sql.guard.jsqltranspiler.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.eclipse.daanse.sql.dialect.api.Dialect;
import org.eclipse.daanse.sql.dialect.db.h2.H2Dialect;
import org.eclipse.daanse.sql.guard.api.SqlGuard;
import org.eclipse.daanse.sql.guard.api.SqlGuardFactory;
import org.eclipse.daanse.sql.guard.api.elements.DatabaseCatalog;
import org.eclipse.daanse.sql.guard.api.elements.DatabaseColumn;
import org.eclipse.daanse.sql.guard.api.elements.DatabaseSchema;
import org.eclipse.daanse.sql.guard.api.elements.DatabaseTable;
import org.eclipse.daanse.sql.guard.api.exception.EmptyStatementGuardException;
import org.eclipse.daanse.sql.guard.api.exception.GuardException;
import org.eclipse.daanse.sql.guard.api.exception.UnallowedStatementTypeGuardException;
import org.eclipse.daanse.sql.guard.api.exception.UnresolvableObjectsGuardException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.stream.Stream;
import org.osgi.test.common.annotation.InjectService;

public class SqlGuardTest {

    private static final String FOO_FACT = "fooFact";

    private static final String VALUE = "value";

    private static final String FOO = "foo";

    private static final String NAME = "name";

    private static final String ID = "id";

    private static final String SCH = "sch";

    private static final String SQL_WITH_FUNCTION_WRONG_COLUMN = "select trim(foo.name1)  from foo";

    private static final String SQL_WITH_FUNCTION_WRONG_TABLE = "select trim(foo1.name)  from foo";

    private static final String SQL_WITH_FUNCTION = "select trim(foo.name)  from foo";

    private static final String SQL_WITH_ALLOWED_FUNCTION = "select %s(foo.name) from foo";

    private static final String SQL_WITH_ALLOWED_FUNCTION_IN_WHERE = "select foo.name from foo where %s(foo.name) = 1";

    private static final String SQL_WITH_ALLOWED_FUNCTION_IN_HAVING = "select foo.name from foo group by foo.name HAVING %s(foo.id) > 5";

    private static final String SQL_WITH_FUNCTION_EXPECTED = "SELECT Trim( \"foo\".\"name\" ) FROM \"sch\".\"foo\"";

    private static final String SQL_WITH_ALLOWED_FUNCTION_EXPECTED = "SELECT %s(\"foo\".\"name\") FROM \"sch\".\"foo\"";

    private static final String SQL_WITH_ALLOWED_FUNCTION__IN_WHERE_EXPECTED = "SELECT \"foo\".\"name\" FROM \"sch\".\"foo\" WHERE %s(\"foo\".\"name\") = 1";

    private static final String SQL_WITH_ALLOWED_FUNCTION__IN_HAVING_EXPECTED = "SELECT \"foo\".\"name\" FROM \"sch\".\"foo\" GROUP BY \"foo\".\"name\" HAVING %s(\"foo\".\"id\") > 5";

    private static final String SQL_WITH_HAVING_WRONG_COLUMN = """
            select %s(foo.id) from foo group by foo.name having foo.name1 = 'tets'""";

    private static final String SQL_WITH_HAVING_WRONG_TABLE1 = """
            select %s(foo.id) from foo group by foo.name having foo1.name = 'tets'""";

    private static final String SQL_WITH_HAVING1 = """
            select %s(foo.id) from foo group by foo.name having foo.name = 'tets'""";

    private static final String SQL_WITH_HAVING1_EXPECTED = """
            SELECT %s("foo"."id") FROM "sch"."foo" GROUP BY "foo"."name" HAVING "foo"."name" = 'tets'""";

    private static final String SQL_WITH_HAVING = """
            select %s(foo.id) from foo group by foo.name having %s(foo.id) > 5""";

    private static final String SQL_WITH_HAVING_EXPECTED = """
            SELECT %s("foo"."id") FROM "sch"."foo" GROUP BY "foo"."name" HAVING %s("foo"."id") > 5""";

    private static final String SQL_WITH_HAVING_WRONG_TABLE = """
            select %s(foo.id) from foo group by foo.name having %s(foo1.id) > 5""";

    private static final String SQL_WITH_AGG_WITH_WRONG_TABLE = """
            select %s(foo1.id) from foo group by foo.name""";

    private static final String SQL_WITH_AGG = """
            select %s(foo.id)  from foo group by foo.name""";

    private static final String SQL_WITH_AGG_EXPECTED = """
            SELECT %s("foo"."id") FROM "sch"."foo" GROUP BY "foo"."name\"""";

    private static final String SQL_WITH_GROUP = "select * from foo group by foo.id, foo.name";

    private static final String SQL_WITH_GROUP_EXPECTED = """
            SELECT "foo"."id", "foo"."name" FROM "sch"."foo" GROUP BY "foo"."id", "foo"."name\"""";

    private static final String TABLE_FOO1_DOES_NOT_EXIST_IN_THE_GIVEN_SCHEMA_SCH = "Table foo1 not found in schema []";

    private static final String SIMPLE_SQL_WITH_WRONG_TABLE = "select * from foo1";

    private static final String SQL_WITH_WRONG_TABLE = """
            select * from foo where foo.id in (select fooFact1.id from fooFact1)
                """;

    private static final String SQL_WITH_CUSTOM_COLUMN = """
            select *, 5 as testColumn from foo where foo.id  = 10""";

    private static final String SQL_WITH_CUSTOM_COLUMN_EXPECTED = """
            SELECT "foo"."id", "foo"."name", 5 AS testColumn FROM "sch"."foo" WHERE "foo"."id" = 10""";

    private static final String SQL_WITH_IN = """
            select * from foo where foo.id in (select fooFact.id from fooFact)""";

    private static final String SQL_WITH_IN_EXPECTED = """
            SELECT "foo"."id", "foo"."name" FROM "sch"."foo" WHERE "foo"."id" IN (SELECT "fooFact"."id" FROM "sch"."fooFact")""";

    private static final String TRIPLE_SELECT_SQL = """
            SELECT * FROM ( SELECT * FROM ( SELECT * FROM foo inner join fooFact on foo.id = fooFact.id ) a ) b""";

    private static final String SELECT_INNER_JOIN_C_D = """
            SELECT * FROM ((SELECT * FROM foo) c inner join fooFact on c.id = fooFact.id ) d""";

    private static final String SELECT_INNER_JOIN_D = """
            SELECT * FROM ( SELECT * FROM foo inner join fooFact on foo.id = fooFact.id ) d""";

    private static final String SELECT_INNER_JOIN = """
            select * from foo inner join fooFact on foo.id = fooFact.id""";

    private static final String SELECT_INNER_JOIN_EXPECTED = """
            SELECT "foo"."id", "foo"."name", "fooFact"."id", "fooFact"."value" FROM "sch"."foo" INNER JOIN "sch"."fooFact" ON "foo"."id" = "fooFact"."id\"""";

    private static final String SELECT_FROM_FOO = "select * from foo";

    private static final String SELECT_FROM_FOO_RESULT = """
            SELECT "foo"."id", "foo"."name" FROM "sch"."foo\"""";

    private static final List<String> AGGREGATIONS = List.of("sum", "count", "distinctcount", "avg");

    private static final List<String> ALLOWED_FUNCTIONS = List.of("DeleteAll", "InsertAll", "UpdateAll", "Modify",
            "deleteAll", "insertAll", "updateAll", "modify");

    private static final List<String> NOT_ALLOWED_FUNCTIONS = List.of("NotDeleteAll", "NotInsertAll", "NotUpdateAll",
            "NotModify", "notDeleteAll", "notInsertAll", "notUpdateAll", "notModify");
    private static final String SQL_SUBSELECT_IN_SELECT_WRONG_COLUMN = """
            SELECT (SELECT foo1.wrongCol FROM foo) AS subCol FROM foo""";

    private static final String SQL_SUBSELECT_IN_SELECT_WRONG_TABLE = """
            SELECT (SELECT wrongTable.id FROM wrongTable) AS subCol FROM foo""";

    private static final String SQL_SUBSELECT_IN_WHERE_WRONG_COLUMN = """
            SELECT foo.id FROM foo WHERE foo.id = (SELECT foo.wrongCol FROM foo LIMIT 1)""";

    private static final String SQL_SUBSELECT_IN_WHERE_WRONG_TABLE = """
            SELECT foo.id FROM foo WHERE foo.id = (SELECT wrongTable.id FROM wrongTable LIMIT 1)""";

    private static final String SQL_EXISTS_WRONG_COLUMN = """
            SELECT foo.id FROM foo WHERE EXISTS (SELECT 1 FROM fooFact WHERE fooFact.wrongCol = foo.id)""";

    private static final String SQL_EXISTS_WRONG_TABLE = """
            SELECT foo.id FROM foo WHERE EXISTS (SELECT 1 FROM wrongTable WHERE wrongTable.id = foo.id)""";

    private static final String SQL_IN_SUBSELECT_WRONG_COLUMN = """
            SELECT foo.id FROM foo WHERE foo.id IN (SELECT fooFact.wrongCol FROM fooFact)""";

    private static final String SQL_NOT_IN_SUBSELECT_WRONG_TABLE = """
            SELECT foo.id FROM foo WHERE foo.id NOT IN (SELECT wrongTable.id FROM wrongTable)""";
    private static final String SQL_ORDER_BY_WRONG_COLUMN = """
            SELECT foo.id, foo.name FROM foo ORDER BY foo.wrongCol""";

    private static final String SQL_ORDER_BY_WRONG_TABLE = """
            SELECT foo.id, foo.name FROM foo ORDER BY wrongTable.id""";

    private static final String SQL_ORDER_BY_EXPRESSION_WRONG_COLUMN = """
            SELECT foo.id FROM foo ORDER BY foo.wrongCol + 1""";
    private static final String SQL_CASE_WHEN_WRONG_COLUMN = """
            SELECT CASE WHEN foo.wrongCol = 1 THEN 'one' ELSE 'other' END FROM foo""";

    private static final String SQL_CASE_THEN_WRONG_COLUMN = """
            SELECT CASE WHEN foo.id = 1 THEN foo.wrongCol ELSE foo.name END FROM foo""";

    private static final String SQL_CASE_ELSE_WRONG_COLUMN = """
            SELECT CASE WHEN foo.id = 1 THEN foo.name ELSE foo.wrongCol END FROM foo""";

    private static final String SQL_CASE_SWITCH_WRONG_COLUMN = """
            SELECT CASE foo.wrongCol WHEN 1 THEN 'one' WHEN 2 THEN 'two' END FROM foo""";
    private static final String SQL_UNION_WRONG_COLUMN = """
            SELECT foo.id FROM foo UNION SELECT fooFact.wrongCol FROM fooFact""";

    private static final String SQL_UNION_WRONG_TABLE = """
            SELECT foo.id FROM foo UNION SELECT wrongTable.id FROM wrongTable""";

    private static final String SQL_UNION_ALL_WRONG_COLUMN = """
            SELECT foo.id FROM foo UNION ALL SELECT fooFact.wrongCol FROM fooFact""";

    private static final String SQL_INTERSECT_WRONG_COLUMN = """
            SELECT foo.id FROM foo INTERSECT SELECT fooFact.wrongCol FROM fooFact""";

    private static final String SQL_EXCEPT_WRONG_COLUMN = """
            SELECT foo.id FROM foo EXCEPT SELECT fooFact.wrongCol FROM fooFact""";

    private static final String SQL_MINUS_WRONG_COLUMN = """
            SELECT foo.id FROM foo MINUS SELECT fooFact.wrongCol FROM fooFact""";

    private static final String SQL_MINUS_WRONG_TABLE = """
            SELECT foo.id FROM foo MINUS SELECT wrongTable.id FROM wrongTable""";
    private static final String SQL_CTE_WRONG_COLUMN = """
            WITH cte AS (SELECT foo.wrongCol FROM foo) SELECT * FROM cte""";

    private static final String SQL_CTE_WRONG_TABLE = """
            WITH cte AS (SELECT wrongTable.id FROM wrongTable) SELECT * FROM cte""";

    private static final String SQL_CTE_REFERENCE_WRONG_COLUMN = """
            WITH cte AS (SELECT foo.id, foo.name FROM foo) SELECT cte.wrongCol FROM cte""";

    private static final String SQL_MULTIPLE_CTE_WRONG_COLUMN = """
            WITH cte1 AS (SELECT foo.id FROM foo),
                cte2 AS (SELECT fooFact.wrongCol FROM fooFact)
            SELECT * FROM cte1, cte2""";

    private static final String SQL_CTE_UPDATE = """
            WITH x AS (UPDATE foo SET name='pwned' WHERE id=1 RETURNING id) SELECT id FROM foo""";

    private static final String SQL_CTE_UPDATE_ALL_ROWS = """
            WITH x AS (UPDATE foo SET name='pwned') SELECT id FROM foo""";

    private static final String SQL_MULTIPLE_CTE_UPDATE = """
            WITH x AS (UPDATE foo SET name='a' RETURNING id),
                y AS (UPDATE foo SET name='b' RETURNING id)
            SELECT id FROM foo""";

    private static final String SQL_CTE_INSERT = """
            WITH x AS (INSERT INTO foo (id, name) VALUES (1, 'a') RETURNING id) SELECT id FROM foo""";

    private static final String SQL_CTE_DELETE = """
            WITH x AS (DELETE FROM foo WHERE id=1 RETURNING id) SELECT id FROM foo""";

    private static final String SQL_NESTED_SUBQUERY_CTE_UPDATE = """
            SELECT foo.id FROM foo
            WHERE foo.id IN (SELECT sub.id FROM (WITH y AS (UPDATE foo SET name='z' RETURNING id) SELECT id FROM foo) sub)""";

    private static final String UPDATE_IS_NOT_PERMITTED = "UPDATE is not permitted.";

    private static final String INSERT_IS_NOT_PERMITTED = "INSERT is not permitted.";

    private static final String DELETE_IS_NOT_PERMITTED = "DELETE is not permitted.";

    private static final String SQL_SELECT_INTO = "SELECT foo.id INTO bar FROM foo";

    private static final String SQL_SELECT_FOR_UPDATE = "SELECT foo.id FROM foo FOR UPDATE";

    private static final String SQL_SELECT_FOR_SHARE = "SELECT foo.id FROM foo FOR SHARE";

    private static final String SQL_UNION_FOR_UPDATE = """
            SELECT foo.id FROM foo UNION SELECT fooFact.id FROM fooFact FOR UPDATE""";

    private static final String SELECT_INTO_IS_NOT_PERMITTED = "SELECT INTO is not permitted.";

    private static final String ROW_LOCKING_IS_NOT_PERMITTED = "Row locking (FOR UPDATE/SHARE) is not permitted.";

    private static final String SELECT_INTO_FILE_OR_VARIABLE_IS_NOT_PERMITTED =
            "SELECT INTO OUTFILE/DUMPFILE/variable is not permitted.";

    private static final String ONLY_ONE_STATEMENT_IS_PERMITTED = "Only a single statement is permitted.";

    // MySQL file/variable targets, parsed since JSqlParser 5.4; INTO @var and INTO TEMP
    // do not parse with the default grammar and must then fail closed.
    private static final String SQL_SELECT_INTO_OUTFILE = "SELECT foo.id INTO OUTFILE '/tmp/x' FROM foo";
    private static final String SQL_SELECT_INTO_OUTFILE_AFTER_FROM = "SELECT foo.id FROM foo INTO OUTFILE '/tmp/x'";
    private static final String SQL_SELECT_INTO_DUMPFILE = "SELECT foo.id INTO DUMPFILE '/tmp/x' FROM foo";
    private static final String SQL_SELECT_INTO_VARIABLE = "SELECT foo.id INTO @v FROM foo";
    private static final String SQL_SELECT_INTO_TEMP = "SELECT foo.id INTO TEMP bar FROM foo";
    private static final String SQL_SELECT_INTO_SCHEMA_QUALIFIED = "SELECT foo.id INTO public.evil FROM foo";

    private static final String SQL_SELECT_FOR_UPDATE_OF = "SELECT foo.id FROM foo FOR UPDATE OF foo";
    private static final String SQL_SELECT_FOR_NO_KEY_UPDATE = "SELECT foo.id FROM foo FOR NO KEY UPDATE";
    private static final String SQL_SELECT_FOR_KEY_SHARE = "SELECT foo.id FROM foo FOR KEY SHARE";
    private static final String SQL_SELECT_FOR_UPDATE_SKIP_LOCKED = "SELECT foo.id FROM foo FOR UPDATE SKIP LOCKED";
    private static final String SQL_SELECT_LOCK_IN_SHARE_MODE = "SELECT foo.id FROM foo LOCK IN SHARE MODE";

    private static final String SQL_TRAILING_DROP = "SELECT foo.id FROM foo; DROP TABLE foo";
    private static final String SQL_TRAILING_SELECT = "SELECT foo.id FROM foo; SELECT foo.name FROM foo";
    private static final String SQL_TRAILING_SEMICOLON = "SELECT foo.id FROM foo;";
    private static final String SQL_COMMENT_ONLY = "/* nothing */";

    private static final String SQL_CORRELATED_EXISTS = """
            SELECT foo.id FROM foo WHERE EXISTS (SELECT 1 FROM fooFact WHERE fooFact.id = foo.id)""";
    private static final String SQL_CORRELATED_SCALAR = """
            SELECT foo.id, (SELECT count(fooFact.id) FROM fooFact WHERE fooFact.id = foo.id) FROM foo""";
    private static final String SQL_WINDOW_FUNCTION = "SELECT sum(foo.id) OVER () FROM foo";
    private static final String SQL_LEFT_JOIN_ON_WRONG_COLUMN = """
            SELECT foo.id FROM foo LEFT JOIN fooFact ON foo.wrongCol = fooFact.id""";

    private static final String SQL_RIGHT_JOIN_ON_WRONG_COLUMN = """
            SELECT foo.id FROM foo RIGHT JOIN fooFact ON foo.id = fooFact.wrongCol""";

    private static final String SQL_CROSS_JOIN_WHERE_WRONG_COLUMN = """
            SELECT foo.id FROM foo CROSS JOIN fooFact WHERE foo.wrongCol = 1""";

    private static final String SQL_FULL_JOIN_ON_WRONG_TABLE = """
            SELECT foo.id FROM foo FULL JOIN wrongTable ON foo.id = wrongTable.id""";

    private static final String SQL_JOIN_SUBSELECT_WRONG_COLUMN = """
            SELECT foo.id FROM foo INNER JOIN (SELECT fooFact.wrongCol FROM fooFact) sub ON foo.id = sub.wrongCol""";
    private static final String SQL_BETWEEN_WRONG_COLUMN = """
            SELECT foo.id FROM foo WHERE foo.wrongCol BETWEEN 1 AND 10""";

    private static final String SQL_LIKE_WRONG_COLUMN = """
            SELECT foo.id FROM foo WHERE foo.wrongCol LIKE '%test%'""";

    private static final String SQL_ARITHMETIC_WRONG_COLUMN = """
            SELECT foo.id + foo.wrongCol FROM foo""";

    private static final String SQL_COMPARISON_WRONG_COLUMN = """
            SELECT foo.id FROM foo WHERE foo.wrongCol > 10""";

    private static final String SQL_AND_WRONG_COLUMN = """
            SELECT foo.id FROM foo WHERE foo.id = 1 AND foo.wrongCol = 2""";

    private static final String SQL_OR_WRONG_COLUMN = """
            SELECT foo.id FROM foo WHERE foo.id = 1 OR foo.wrongCol = 2""";

    private static final String SQL_NOT_WRONG_COLUMN = """
            SELECT foo.id FROM foo WHERE NOT foo.wrongCol = 1""";

    private static final String SQL_IS_NULL_WRONG_COLUMN = """
            SELECT foo.id FROM foo WHERE foo.wrongCol IS NULL""";

    private static final String SQL_IS_NOT_NULL_WRONG_COLUMN = """
            SELECT foo.id FROM foo WHERE foo.wrongCol IS NOT NULL""";

    private static final String SQL_IN_LIST_WRONG_COLUMN = """
            SELECT foo.id FROM foo WHERE foo.wrongCol IN (1, 2, 3)""";

    private static final String SQL_COALESCE_WRONG_COLUMN = """
            SELECT COALESCE(foo.wrongCol, foo.name) FROM foo""";

    private static final String SQL_NULLIF_WRONG_COLUMN = """
            SELECT NULLIF(foo.wrongCol, foo.name) FROM foo""";
    private static final String SQL_DEEPLY_NESTED_WRONG_COLUMN = """
            SELECT * FROM (SELECT * FROM (SELECT foo.wrongCol FROM foo) a) b""";

    private static final String SQL_CORRELATED_SUBQUERY_WRONG_COLUMN = """
            SELECT foo.id FROM foo WHERE foo.id = (SELECT MAX(fooFact.wrongCol) FROM fooFact WHERE fooFact.id = foo.id)""";

    private static final String SQL_MULTIPLE_SUBQUERIES_WRONG_COLUMN = """
            SELECT foo.id FROM foo
            WHERE foo.id IN (SELECT fooFact.id FROM fooFact)
            AND foo.name IN (SELECT fooFact.wrongCol FROM fooFact)""";
    private static final String SQL_FUNCTION_NESTED_WRONG_COLUMN = """
            SELECT UPPER(TRIM(foo.wrongCol)) FROM foo""";

    private static final String SQL_FUNCTION_MULTIPLE_PARAMS_WRONG_COLUMN = """
            SELECT CONCAT(foo.name, foo.wrongCol) FROM foo""";

    private static final String SQL_AGGREGATE_IN_SUBSELECT_WRONG_COLUMN = """
            SELECT foo.id FROM foo WHERE foo.id > (SELECT AVG(fooFact.wrongCol) FROM fooFact)""";
    private static final String SQL_DISTINCT_WRONG_COLUMN = """
            SELECT DISTINCT foo.wrongCol FROM foo""";

    private static final String SQL_ALL_WRONG_COLUMN = """
            SELECT ALL foo.wrongCol FROM foo""";

    private static final String SQL_COUNT_DISTINCT_WRONG_COLUMN = """
            SELECT COUNT(DISTINCT foo.wrongCol) FROM foo""";
    private static final String SQL_VALID_SUBSELECT = """
            SELECT foo.id FROM foo WHERE foo.id IN (SELECT fooFact.id FROM fooFact)""";

    private static final String SQL_VALID_CTE = """
            WITH cte AS (SELECT foo.id, foo.name FROM foo) SELECT cte.id FROM cte""";

    private static final String SQL_VALID_UNION = """
            SELECT foo.id FROM foo UNION SELECT fooFact.id FROM fooFact""";

    private static final String SQL_VALID_LEFT_JOIN = """
            SELECT foo.id, fooFact.value FROM foo LEFT JOIN fooFact ON foo.id = fooFact.id""";

    private static final String SQL_VALID_CASE = """
            SELECT CASE WHEN foo.id = 1 THEN foo.name ELSE 'unknown' END FROM foo""";

    private static final String SQL_VALID_ORDER_BY = """
            SELECT foo.id, foo.name FROM foo ORDER BY foo.id DESC, foo.name ASC""";

    private static Dialect dialect;

    private static final String CAT = "FoodMart";

    private static final String SELECT_FROM_QUALIFIED_FOO = "select * from sch.foo";

    private static final String SELECT_FROM_CATALOG_QUALIFIED_FOO = "select * from FoodMart.sch.foo";

    private static final String SELECT_QUALIFIED_COLUMNS_FROM_QUALIFIED_FOO = "select sch.foo.id, FoodMart.sch.foo.name from sch.foo";

    @BeforeAll
    public static void setUp() {
        dialect = new H2Dialect();
    }

    @Nested
    @DisplayName("Basic SQL Guard Tests")
    class BasicTests {

        @Test
        void testName(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            String result = guard.guard(SELECT_FROM_FOO);
            assertThat(result).isEqualTo(SELECT_FROM_FOO_RESULT);
        }

        /**
         * JSqlParser reads two or more blank lines as the end of a statement: a formatted query with an empty
         * paragraph in it was refused as two broken statements. Blank lines are whitespace.
         */
        @Test
        void aQueryWithBlankLinesInItIsOneStatement(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            SqlGuard guard = sqlGuardFactory.create("", SCH, schemaWithTwoTableTwoCol(), List.of(), dialect);
            assertThat(guard.guard("select *\n\n\n\nfrom foo")).isEqualTo(SELECT_FROM_FOO_RESULT);
            assertThat(guard.guard("select *\r\n  \r\n\t\r\n\r\nfrom foo")).isEqualTo(SELECT_FROM_FOO_RESULT);
        }

        /** Two statements separated only by blank lines stay refused: collapsing them gives no valid statement. */
        @Test
        void twoStatementsSeparatedByBlankLinesAreStillRefused(@InjectService SqlGuardFactory sqlGuardFactory) {
            SqlGuard guard = sqlGuardFactory.create("", SCH, schemaWithTwoTableTwoCol(), List.of(), dialect);
            assertThatThrownBy(() -> guard.guard("select * from foo\n\n\n\ndelete from foo"))
                    .isInstanceOf(GuardException.class);
        }

        /** Blank lines inside a string literal are data and reach the database as written. */
        @Test
        void blankLinesInALiteralStay(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            SqlGuard guard = sqlGuardFactory.create("", SCH, schemaWithTwoTableTwoCol(), List.of(), dialect);
            assertThat(guard.guard("select * from foo where foo.name = 'a\n\n\nb'")).contains("'a\n\n\nb'");
        }

        /** The expanded * of a quoted, qualified table must not split the quoted name. */
        @org.junit.jupiter.params.ParameterizedTest(name = "star over {0}")
        @org.junit.jupiter.params.provider.ValueSource(strings = { "select * from \"sch\".\"foo\"",
                "select * from sch.foo", "select * from \"foo\"" })
        void testQualifiedStarKeepsQuotedNamesWhole(String sql, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            String result = guard.guard(sql);
            assertThat(result).isEqualTo(SELECT_FROM_FOO_RESULT).doesNotContain("\"\"");
        }

        @Test
        void testInnerJoin(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            String result = guard.guard(SELECT_INNER_JOIN);
            assertThat(result).isEqualTo(SELECT_INNER_JOIN_EXPECTED);
        }

        /**
         * The derived table returns two columns named id. The resolver writes the outer
         * star with a second one named id_1, a column the database does not have: the
         * statement is refused, not sent broken.
         */
        @Test
        void testInnerJoin1(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SELECT_INNER_JOIN_C_D)).isInstanceOf(UnresolvableObjectsGuardException.class)
                    .hasMessageContaining("id_1");
        }

        /**
         * The derived table returns two columns named id. The resolver writes the outer
         * star with a second one named id_1, a column the database does not have: the
         * statement is refused, not sent broken.
         */
        @Test
        void testInnerJoin2(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SELECT_INNER_JOIN_D)).isInstanceOf(UnresolvableObjectsGuardException.class)
                    .hasMessageContaining("id_1");
        }

        /**
         * The derived table returns two columns named id. The resolver writes the outer
         * star with a second one named id_1, a column the database does not have: the
         * statement is refused, not sent broken.
         */
        @Test
        void testTripleSelect(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(TRIPLE_SELECT_SQL)).isInstanceOf(UnresolvableObjectsGuardException.class)
                    .hasMessageContaining("id_1");
        }

        @Test
        void testWhere(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            String result = guard.guard(SQL_WITH_IN);
            assertThat(result).isEqualTo(SQL_WITH_IN_EXPECTED);
        }

        @Test
        void testAdditionalColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            String result = guard.guard(SQL_WITH_CUSTOM_COLUMN);
            assertThat(result).isEqualTo(SQL_WITH_CUSTOM_COLUMN_EXPECTED);
        }

        @Test
        void testUndefinedTable(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_WITH_WRONG_TABLE)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void test(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SIMPLE_SQL_WITH_WRONG_TABLE))
                    .isInstanceOf(UnresolvableObjectsGuardException.class)
                    .hasMessage(TABLE_FOO1_DOES_NOT_EXIST_IN_THE_GIVEN_SCHEMA_SCH);
        }

        @Test
        void testGroup(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            String result = guard.guard(SQL_WITH_GROUP);
            assertThat(result).isEqualTo(SQL_WITH_GROUP_EXPECTED);
        }

        @ParameterizedTest(name = "aggregation {0}")
        @ValueSource(strings = { "sum", "count", "distinctcount", "avg" })
        void testAggregationBasic(String agg, @InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, AGGREGATIONS, dialect);
            String result = guard.guard(String.format(SQL_WITH_AGG, agg));
            assertThat(result).isEqualTo(String.format(SQL_WITH_AGG_EXPECTED, agg));
        }

        @ParameterizedTest(name = "aggregation {0} with wrong table")
        @ValueSource(strings = { "sum", "count", "distinctcount", "avg" })
        void testAggregationWrongTable(String agg, @InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, AGGREGATIONS, dialect);
            assertThatThrownBy(() -> guard.guard(String.format(SQL_WITH_AGG_WITH_WRONG_TABLE, agg)))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @ParameterizedTest(name = "aggregation {0} in HAVING clause")
        @ValueSource(strings = { "sum", "count", "distinctcount", "avg" })
        void testAggregationHaving(String agg, @InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, AGGREGATIONS, dialect);
            String result = guard.guard(String.format(SQL_WITH_HAVING, agg, agg));
            assertThat(result).isEqualTo(String.format(SQL_WITH_HAVING_EXPECTED, agg, agg));
        }

        @ParameterizedTest(name = "aggregation {0} in HAVING with wrong table")
        @ValueSource(strings = { "sum", "count", "distinctcount", "avg" })
        void testAggregationHavingWrongTable(String agg, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, AGGREGATIONS, dialect);
            assertThatThrownBy(() -> guard.guard(String.format(SQL_WITH_HAVING_WRONG_TABLE, agg, agg)))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @ParameterizedTest(name = "aggregation {0} in HAVING with simple condition")
        @ValueSource(strings = { "sum", "count", "distinctcount", "avg" })
        void testAggregationHavingSimple(String agg, @InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, AGGREGATIONS, dialect);
            String result = guard.guard(String.format(SQL_WITH_HAVING1, agg));
            assertThat(result).isEqualTo(String.format(SQL_WITH_HAVING1_EXPECTED, agg));
        }

        @ParameterizedTest(name = "aggregation {0} in HAVING with wrong table variant")
        @ValueSource(strings = { "sum", "count", "distinctcount", "avg" })
        void testAggregationHavingWrongTableVariant(String agg, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, AGGREGATIONS, dialect);
            assertThatThrownBy(() -> guard.guard(String.format(SQL_WITH_HAVING_WRONG_TABLE1, agg)))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @ParameterizedTest(name = "aggregation {0} in HAVING with wrong column")
        @ValueSource(strings = { "sum", "count", "distinctcount", "avg" })
        void testAggregationHavingWrongColumn(String agg, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, AGGREGATIONS, dialect);
            assertThatThrownBy(() -> guard.guard(String.format(SQL_WITH_HAVING_WRONG_COLUMN, agg)))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testFunctions(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            // TRIM is a function: the whitelist names it
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of("trim"), dialect);
            String result = guard.guard(SQL_WITH_FUNCTION);
            assertThat(result).isEqualTo(SQL_WITH_FUNCTION_EXPECTED);
            assertThatThrownBy(() -> guard.guard(SQL_WITH_FUNCTION_WRONG_TABLE)).isInstanceOf(UnresolvableObjectsGuardException.class);
            assertThatThrownBy(() -> guard.guard(SQL_WITH_FUNCTION_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }
    }

    @Nested
    @DisplayName("Function Whitelist Tests")
    class FunctionWhitelistTests {

        static Stream<String> allowedFunctions() {
            return ALLOWED_FUNCTIONS.stream();
        }

        static Stream<String> notAllowedFunctions() {
            return NOT_ALLOWED_FUNCTIONS.stream();
        }

        @ParameterizedTest(name = "function {0} in SELECT with exact whitelist")
        @MethodSource("allowedFunctions")
        void testAllowedFunctionInSelectExact(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, ALLOWED_FUNCTIONS, dialect);
            String result = guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION, fun));
            assertThat(result).isEqualTo(String.format(SQL_WITH_ALLOWED_FUNCTION_EXPECTED, fun));
        }

        @ParameterizedTest(name = "function {0} in WHERE with exact whitelist")
        @MethodSource("allowedFunctions")
        void testAllowedFunctionInWhereExact(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, ALLOWED_FUNCTIONS, dialect);
            String result = guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION_IN_WHERE, fun));
            assertThat(result).isEqualTo(String.format(SQL_WITH_ALLOWED_FUNCTION__IN_WHERE_EXPECTED, fun));
        }

        @ParameterizedTest(name = "function {0} in HAVING with exact whitelist")
        @MethodSource("allowedFunctions")
        void testAllowedFunctionInHavingExact(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, ALLOWED_FUNCTIONS, dialect);
            String result = guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION_IN_HAVING, fun));
            assertThat(result).isEqualTo(String.format(SQL_WITH_ALLOWED_FUNCTION__IN_HAVING_EXPECTED, fun));
        }

        @ParameterizedTest(name = "function {0} in SELECT with wildcard whitelist")
        @MethodSource("allowedFunctions")
        void testAllowedFunctionInSelectWildcard(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(".*"), dialect);
            String result = guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION, fun));
            assertThat(result).isEqualTo(String.format(SQL_WITH_ALLOWED_FUNCTION_EXPECTED, fun));
        }

        @ParameterizedTest(name = "function {0} in WHERE with wildcard whitelist")
        @MethodSource("allowedFunctions")
        void testAllowedFunctionInWhereWildcard(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(".*"), dialect);
            String result = guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION_IN_WHERE, fun));
            assertThat(result).isEqualTo(String.format(SQL_WITH_ALLOWED_FUNCTION__IN_WHERE_EXPECTED, fun));
        }

        @ParameterizedTest(name = "function {0} in HAVING with wildcard whitelist")
        @MethodSource("allowedFunctions")
        void testAllowedFunctionInHavingWildcard(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(".*"), dialect);
            String result = guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION_IN_HAVING, fun));
            assertThat(result).isEqualTo(String.format(SQL_WITH_ALLOWED_FUNCTION__IN_HAVING_EXPECTED, fun));
        }

        @ParameterizedTest(name = "function {0} in SELECT with regex whitelist")
        @MethodSource("allowedFunctions")
        void testAllowedFunctionInSelectRegex(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of("Delete.*", "Insert.*",
                    "UpdateAll", "Modify.*", "delete.*", "insert.*", "update.*", "modify"), dialect);
            String result = guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION, fun));
            assertThat(result).isEqualTo(String.format(SQL_WITH_ALLOWED_FUNCTION_EXPECTED, fun));
        }

        @ParameterizedTest(name = "function {0} in WHERE with regex whitelist")
        @MethodSource("allowedFunctions")
        void testAllowedFunctionInWhereRegex(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of("Delete.*", "Insert.*",
                    "UpdateAll", "Modify.*", "delete.*", "insert.*", "update.*", "modify"), dialect);
            String result = guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION_IN_WHERE, fun));
            assertThat(result).isEqualTo(String.format(SQL_WITH_ALLOWED_FUNCTION__IN_WHERE_EXPECTED, fun));
        }

        @ParameterizedTest(name = "function {0} in HAVING with regex whitelist")
        @MethodSource("allowedFunctions")
        void testAllowedFunctionInHavingRegex(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of("Delete.*", "Insert.*",
                    "UpdateAll", "Modify.*", "delete.*", "insert.*", "update.*", "modify"), dialect);
            String result = guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION_IN_HAVING, fun));
            assertThat(result).isEqualTo(String.format(SQL_WITH_ALLOWED_FUNCTION__IN_HAVING_EXPECTED, fun));
        }

        @ParameterizedTest(name = "function {0} blocked with empty whitelist in SELECT")
        @MethodSource("allowedFunctions")
        void testFunctionBlockedEmptyWhitelistSelect(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION, fun))).isInstanceOf(GuardException.class);
        }

        @ParameterizedTest(name = "function {0} blocked with empty whitelist in WHERE")
        @MethodSource("allowedFunctions")
        void testFunctionBlockedEmptyWhitelistWhere(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION_IN_WHERE, fun)))
                    .isInstanceOf(GuardException.class);
        }

        @ParameterizedTest(name = "function {0} blocked with empty whitelist in HAVING")
        @MethodSource("allowedFunctions")
        void testFunctionBlockedEmptyWhitelistHaving(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION_IN_HAVING, fun)))
                    .isInstanceOf(GuardException.class);
        }

        @ParameterizedTest(name = "function {0} blocked with wrong patterns in SELECT")
        @MethodSource("allowedFunctions")
        void testFunctionBlockedWrongPatternsSelect(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of("Dalete.*", "Iinsert.*",
                    "UupdateAll", "Moodify.*", "ddelete.*", "insertt.*", "uppdate.*", "moodify"), dialect);
            assertThatThrownBy(() -> guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION, fun))).isInstanceOf(GuardException.class);
        }

        @ParameterizedTest(name = "function {0} blocked with wrong patterns in WHERE")
        @MethodSource("allowedFunctions")
        void testFunctionBlockedWrongPatternsWhere(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of("Dalete.*", "Iinsert.*",
                    "UupdateAll", "Moodify.*", "ddelete.*", "insertt.*", "uppdate.*", "moodify"), dialect);
            assertThatThrownBy(() -> guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION_IN_WHERE, fun)))
                    .isInstanceOf(GuardException.class);
        }

        @ParameterizedTest(name = "function {0} blocked with wrong patterns in HAVING")
        @MethodSource("allowedFunctions")
        void testFunctionBlockedWrongPatternsHaving(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of("Dalete.*", "Iinsert.*",
                    "UupdateAll", "Moodify.*", "ddelete.*", "insertt.*", "uppdate.*", "moodify"), dialect);
            assertThatThrownBy(() -> guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION_IN_HAVING, fun)))
                    .isInstanceOf(GuardException.class);
        }

        @ParameterizedTest(name = "unquoted {0} matches the lower-case whitelist")
        @org.junit.jupiter.params.provider.ValueSource(strings = { "sum", "SUM", "Sum", "sUm" })
        void testUnquotedFunctionMatchesCaseInsensitively(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, AGGREGATIONS, dialect);
            String result = guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION, fun));
            assertThat(result).isEqualToIgnoringCase(String.format(SQL_WITH_ALLOWED_FUNCTION_EXPECTED, "sum"));
        }

        @ParameterizedTest(name = "quoted {0} does not match the whitelist entry sum")
        @org.junit.jupiter.params.provider.ValueSource(strings = { "\"SUM\"", "\"Sum\"", "\"sum\"" })
        void testQuotedFunctionStaysExact(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, AGGREGATIONS, dialect);
            assertThatThrownBy(() -> guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION, fun)))
                    .isInstanceOf(GuardException.class).hasMessage("Query has disallowed functions.");
        }

        @ParameterizedTest(name = "case-insensitivity does not widen the whitelist: {0} blocked")
        @org.junit.jupiter.params.provider.ValueSource(strings = { "SUMX", "PG_SLEEP", "Summary" })
        void testCaseInsensitiveMatchStaysAnchored(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, AGGREGATIONS, dialect);
            assertThatThrownBy(() -> guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION, fun)))
                    .isInstanceOf(GuardException.class);
        }

        @ParameterizedTest(name = "not-allowed function {0} blocked in SELECT")
        @MethodSource("notAllowedFunctions")
        void testNotAllowedFunctionBlockedSelect(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, ALLOWED_FUNCTIONS, dialect);
            assertThatThrownBy(() -> guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION, fun))).isInstanceOf(GuardException.class);
        }

        @ParameterizedTest(name = "not-allowed function {0} blocked in WHERE")
        @MethodSource("notAllowedFunctions")
        void testNotAllowedFunctionBlockedWhere(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, ALLOWED_FUNCTIONS, dialect);
            assertThatThrownBy(() -> guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION_IN_WHERE, fun)))
                    .isInstanceOf(GuardException.class);
        }

        @ParameterizedTest(name = "not-allowed function {0} blocked in HAVING")
        @MethodSource("notAllowedFunctions")
        void testNotAllowedFunctionBlockedHaving(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, ALLOWED_FUNCTIONS, dialect);
            assertThatThrownBy(() -> guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION_IN_HAVING, fun)))
                    .isInstanceOf(GuardException.class);
        }

        @ParameterizedTest(name = "allowed function {0} passes with specific whitelist in SELECT")
        @MethodSource("allowedFunctions")
        void testAllowedFunctionPassesWithWhitelistSelect(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, ALLOWED_FUNCTIONS, dialect);
            String result = guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION, fun));
            assertThat(result).isEqualTo(String.format(SQL_WITH_ALLOWED_FUNCTION_EXPECTED, fun));
        }

        @ParameterizedTest(name = "allowed function {0} passes with specific whitelist in WHERE")
        @MethodSource("allowedFunctions")
        void testAllowedFunctionPassesWithWhitelistWhere(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, ALLOWED_FUNCTIONS, dialect);
            String result = guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION_IN_WHERE, fun));
            assertThat(result).isEqualTo(String.format(SQL_WITH_ALLOWED_FUNCTION__IN_WHERE_EXPECTED, fun));
        }

        @ParameterizedTest(name = "allowed function {0} passes with specific whitelist in HAVING")
        @MethodSource("allowedFunctions")
        void testAllowedFunctionPassesWithWhitelistHaving(String fun, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, ALLOWED_FUNCTIONS, dialect);
            String result = guard.guard(String.format(SQL_WITH_ALLOWED_FUNCTION_IN_HAVING, fun));
            assertThat(result).isEqualTo(String.format(SQL_WITH_ALLOWED_FUNCTION__IN_HAVING_EXPECTED, fun));
        }
    }

    private DatabaseCatalog schemaWithOneTable2Col() {
        DatabaseColumn colIdFooTable = mock(DatabaseColumn.class);
        when(colIdFooTable.getName()).thenReturn(ID);

        DatabaseColumn colNameFooTable = mock(DatabaseColumn.class);
        when(colNameFooTable.getName()).thenReturn(NAME);

        DatabaseTable fooTable = mock(DatabaseTable.class);
        when(fooTable.getName()).thenReturn(FOO);
        when(fooTable.getDatabaseColumns()).thenReturn(List.of(colIdFooTable, colNameFooTable));

        DatabaseSchema databaseSchema = mock(DatabaseSchema.class);
        when(databaseSchema.getName()).thenReturn(SCH);
        when(databaseSchema.getDatabaseTables()).thenReturn(List.of(fooTable));

        DatabaseCatalog databaseCatalog = mock(DatabaseCatalog.class);
        when(databaseCatalog.getName()).thenReturn(null);
        when(databaseCatalog.getDatabaseSchemas()).thenReturn(List.of(databaseSchema));
        return databaseCatalog;
    }

    private DatabaseCatalog schemaWithTwoTableTwoCol() {
        DatabaseColumn colIdFooTable = mock(DatabaseColumn.class);
        when(colIdFooTable.getName()).thenReturn(ID);

        DatabaseColumn colNameFooTable = mock(DatabaseColumn.class);
        when(colNameFooTable.getName()).thenReturn(NAME);

        DatabaseTable fooTable = mock(DatabaseTable.class);
        when(fooTable.getName()).thenReturn(FOO);
        when(fooTable.getDatabaseColumns()).thenReturn(List.of(colIdFooTable, colNameFooTable));

        DatabaseColumn colIdFooFactTable = mock(DatabaseColumn.class);
        when(colIdFooFactTable.getName()).thenReturn(ID);

        DatabaseColumn colValueFooFactTable = mock(DatabaseColumn.class);
        when(colValueFooFactTable.getName()).thenReturn(VALUE);

        DatabaseTable fooTableFact = mock(DatabaseTable.class);
        when(fooTableFact.getName()).thenReturn(FOO_FACT);
        when(fooTableFact.getDatabaseColumns()).thenReturn(List.of(colIdFooFactTable, colValueFooFactTable));

        DatabaseSchema databaseSchema = mock(DatabaseSchema.class);
        when(databaseSchema.getName()).thenReturn(SCH);
        when(databaseSchema.getDatabaseTables()).thenReturn(List.of(fooTable, fooTableFact));

        DatabaseCatalog databaseCatalog = mock(DatabaseCatalog.class);
        when(databaseCatalog.getName()).thenReturn(null);
        when(databaseCatalog.getDatabaseSchemas()).thenReturn(List.of(databaseSchema));
        return databaseCatalog;
    }

    @Nested
    @DisplayName("Subselect Security Tests")
    class SubselectSecurityTests {

        @Test
        void testSubselectInSelectWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_SUBSELECT_IN_SELECT_WRONG_COLUMN))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testSubselectInSelectWrongTable(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_SUBSELECT_IN_SELECT_WRONG_TABLE))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testSubselectInWhereWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_SUBSELECT_IN_WHERE_WRONG_COLUMN))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testSubselectInWhereWrongTable(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_SUBSELECT_IN_WHERE_WRONG_TABLE))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testExistsWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_EXISTS_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testExistsWrongTable(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_EXISTS_WRONG_TABLE)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testInSubselectWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_IN_SUBSELECT_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testNotInSubselectWrongTable(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_NOT_IN_SUBSELECT_WRONG_TABLE)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }
    }

    @Nested
    @DisplayName("ORDER BY Security Tests")
    class OrderBySecurityTests {

        @Test
        void testOrderByWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_ORDER_BY_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testOrderByWrongTable(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_ORDER_BY_WRONG_TABLE)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testOrderByExpressionWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_ORDER_BY_EXPRESSION_WRONG_COLUMN))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);
        }
    }

    @Nested
    @DisplayName("CASE Expression Security Tests")
    class CaseExpressionSecurityTests {

        @Test
        void testCaseWhenWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_CASE_WHEN_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testCaseThenWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_CASE_THEN_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testCaseElseWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_CASE_ELSE_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testCaseSwitchWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_CASE_SWITCH_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }
    }

    @Nested
    @DisplayName("Set Operations Security Tests (UNION/INTERSECT/EXCEPT/MINUS)")
    class SetOperationsSecurityTests {

        @Test
        void testUnionWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_UNION_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testUnionWrongTable(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_UNION_WRONG_TABLE)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testUnionAllWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_UNION_ALL_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testIntersectWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_INTERSECT_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testExceptWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_EXCEPT_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testMinusWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_MINUS_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testMinusWrongTable(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_MINUS_WRONG_TABLE)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }
    }

    @Nested
    @DisplayName("CTE (WITH Clause) Security Tests")
    class CteSecurityTests {

        @Test
        void testCteWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_CTE_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testCteWrongTable(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_CTE_WRONG_TABLE)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testCteReferenceWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_CTE_REFERENCE_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testMultipleCteWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_MULTIPLE_CTE_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }
    }

    @Nested
    @DisplayName("CTE Data-Modifying (DML) Security Tests")
    class CteDmlSecurityTests {

        // A data-modifying CTE parses as a Select and resolves against the whitelisted
        // table, so it must be rejected by the read-only gate, not the column resolver.

        @Test
        void testCteUpdate(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_CTE_UPDATE))
                    .isInstanceOf(GuardException.class)
                    .hasMessage(UPDATE_IS_NOT_PERMITTED);
        }

        @Test
        void testCteUpdateAllRows(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_CTE_UPDATE_ALL_ROWS))
                    .isInstanceOf(GuardException.class)
                    .hasMessage(UPDATE_IS_NOT_PERMITTED);
        }

        @Test
        void testMultipleCteUpdate(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_MULTIPLE_CTE_UPDATE))
                    .isInstanceOf(GuardException.class)
                    .hasMessage(UPDATE_IS_NOT_PERMITTED);
        }

        @Test
        void testCteInsert(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_CTE_INSERT))
                    .isInstanceOf(GuardException.class)
                    .hasMessage(INSERT_IS_NOT_PERMITTED);
        }

        @Test
        void testCteDelete(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_CTE_DELETE))
                    .isInstanceOf(GuardException.class)
                    .hasMessage(DELETE_IS_NOT_PERMITTED);
        }

        @Test
        void testNestedSubqueryCteUpdate(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_NESTED_SUBQUERY_CTE_UPDATE))
                    .isInstanceOf(GuardException.class)
                    .hasMessage(UPDATE_IS_NOT_PERMITTED);
        }

        @Test
        void testValidCteStillPasses(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertNotNull(guard.guard(SQL_VALID_CTE));
        }
    }

    @Nested
    @DisplayName("Side-Effecting Select Security Tests (SELECT INTO / FOR UPDATE)")
    class SideEffectingSelectSecurityTests {

        // These parse as a Select but are not read-only: SELECT INTO writes a table,
        // FOR UPDATE/SHARE takes row locks. They must be rejected by the read-only gate.

        @Test
        void testSelectInto(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_SELECT_INTO))
                    .isInstanceOf(GuardException.class)
                    .hasMessage(SELECT_INTO_IS_NOT_PERMITTED);
        }

        @Test
        void testSelectForUpdate(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_SELECT_FOR_UPDATE))
                    .isInstanceOf(GuardException.class)
                    .hasMessage(ROW_LOCKING_IS_NOT_PERMITTED);
        }

        @Test
        void testSelectForShare(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_SELECT_FOR_SHARE))
                    .isInstanceOf(GuardException.class)
                    .hasMessage(ROW_LOCKING_IS_NOT_PERMITTED);
        }

        @Test
        void testUnionForUpdate(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_UNION_FOR_UPDATE))
                    .isInstanceOf(GuardException.class)
                    .hasMessage(ROW_LOCKING_IS_NOT_PERMITTED);
        }

        @Test
        void testSelectIntoSchemaQualified(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_SELECT_INTO_SCHEMA_QUALIFIED))
                    .isInstanceOf(GuardException.class)
                    .hasMessage(SELECT_INTO_IS_NOT_PERMITTED);
        }

        @ParameterizedTest
        @ValueSource(strings = { SQL_SELECT_INTO_OUTFILE, SQL_SELECT_INTO_OUTFILE_AFTER_FROM, SQL_SELECT_INTO_DUMPFILE })
        void testSelectIntoFile(String sql, @InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(sql))
                    .isInstanceOf(GuardException.class)
                    .hasMessage(SELECT_INTO_FILE_OR_VARIABLE_IS_NOT_PERMITTED);
        }

        @ParameterizedTest
        @ValueSource(strings = { SQL_SELECT_FOR_UPDATE_OF, SQL_SELECT_FOR_NO_KEY_UPDATE, SQL_SELECT_FOR_KEY_SHARE,
                SQL_SELECT_FOR_UPDATE_SKIP_LOCKED })
        void testSelectRowLockVariants(String sql, @InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(sql))
                    .isInstanceOf(GuardException.class)
                    .hasMessage(ROW_LOCKING_IS_NOT_PERMITTED);
        }

        // Not parsed by the default grammar today: whatever the parser does with them in
        // a future version, the guard must never let them through.
        @ParameterizedTest
        @ValueSource(strings = { SQL_SELECT_INTO_VARIABLE, SQL_SELECT_INTO_TEMP, SQL_SELECT_LOCK_IN_SHARE_MODE })
        void testSideEffectingSelectFailsClosed(String sql, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(sql)).isInstanceOf(GuardException.class);
        }
    }

    @Nested
    @DisplayName("Script Security Tests (multiple statements)")
    class ScriptSecurityTests {

        // CCJSqlParserUtil.parse() stops after the first statement, so a trailing
        // statement would otherwise be silently dropped instead of rejected.

        @ParameterizedTest
        @ValueSource(strings = { SQL_TRAILING_DROP, SQL_TRAILING_SELECT })
        void testTrailingStatementIsRejected(String sql, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(sql))
                    .isInstanceOf(UnallowedStatementTypeGuardException.class)
                    .hasMessage(ONLY_ONE_STATEMENT_IS_PERMITTED);
        }

        @Test
        void testTrailingSemicolonStillPasses(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThat(guard.guard(SQL_TRAILING_SEMICOLON)).doesNotContain(";");
        }

        @Test
        void testCommentOnlyIsEmpty(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_COMMENT_ONLY)).isInstanceOf(EmptyStatementGuardException.class);
        }
    }

    @Nested
    @DisplayName("JOIN Security Tests")
    class JoinSecurityTests {

        @Test
        void testLeftJoinOnWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_LEFT_JOIN_ON_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testRightJoinOnWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_RIGHT_JOIN_ON_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testCrossJoinWhereWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_CROSS_JOIN_WHERE_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testFullJoinOnWrongTable(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_FULL_JOIN_ON_WRONG_TABLE)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testJoinSubselectWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_JOIN_SUBSELECT_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }
    }

    @Nested
    @DisplayName("Expression Security Tests")
    class ExpressionSecurityTests {

        @Test
        void testBetweenWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_BETWEEN_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testLikeWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_LIKE_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testArithmeticWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_ARITHMETIC_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testComparisonWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_COMPARISON_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testAndWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_AND_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testOrWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_OR_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testNotWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_NOT_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testIsNullWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_IS_NULL_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testIsNotNullWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_IS_NOT_NULL_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testInListWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_IN_LIST_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testCoalesceWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_COALESCE_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testNullifWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_NULLIF_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }
    }

    @Nested
    @DisplayName("Nested and Complex Query Security Tests")
    class NestedQuerySecurityTests {

        @Test
        void testDeeplyNestedWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_DEEPLY_NESTED_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testCorrelatedSubqueryWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of("MAX", "AVG"), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_CORRELATED_SUBQUERY_WRONG_COLUMN))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testMultipleSubqueriesWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_MULTIPLE_SUBQUERIES_WRONG_COLUMN))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);
        }
    }

    @Nested
    @DisplayName("Function Parameter Security Tests")
    class FunctionParameterSecurityTests {

        @Test
        void testFunctionNestedWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_FUNCTION_NESTED_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testFunctionMultipleParamsWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_FUNCTION_MULTIPLE_PARAMS_WRONG_COLUMN))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testAggregateInSubselectWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of("AVG"), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_AGGREGATE_IN_SUBSELECT_WRONG_COLUMN))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);
        }
    }

    @Nested
    @DisplayName("DISTINCT and ALL Security Tests")
    class DistinctAllSecurityTests {

        @Test
        void testDistinctWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_DISTINCT_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testAllWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_ALL_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void testCountDistinctWrongColumn(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of("count"), dialect);
            assertThatThrownBy(() -> guard.guard(SQL_COUNT_DISTINCT_WRONG_COLUMN)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }
    }

    @Nested
    @DisplayName("Positive Tests - Valid Queries Should Pass")
    class PositiveTests {

        // Correlated sub queries resolve against the enclosing query since jsqltranspiler 1.13.
        @ParameterizedTest
        @ValueSource(strings = { SQL_CORRELATED_EXISTS, SQL_CORRELATED_SCALAR })
        void testCorrelatedSubqueryPasses(String sql, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, AGGREGATIONS, dialect);
            assertThat(guard.guard(sql)).isNotNull();
        }

        @Test
        void testWindowFunctionPasses(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, AGGREGATIONS, dialect);
            assertThat(guard.guard(SQL_WINDOW_FUNCTION)).contains("OVER");
        }

        @Test
        void testValidSubselect(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            String result = guard.guard(SQL_VALID_SUBSELECT);
            assertNotNull(result);
        }

        @Test
        void testValidCte(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            String result = guard.guard(SQL_VALID_CTE);
            assertNotNull(result);
        }

        @Test
        void testValidUnion(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            String result = guard.guard(SQL_VALID_UNION);
            assertNotNull(result);
        }

        @Test
        void testValidLeftJoin(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithTwoTableTwoCol();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            String result = guard.guard(SQL_VALID_LEFT_JOIN);
            assertNotNull(result);
        }

        @Test
        void testValidCase(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            String result = guard.guard(SQL_VALID_CASE);
            assertNotNull(result);
        }

        @Test
        void testValidOrderBy(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            DatabaseCatalog databaseCatalog = schemaWithOneTable2Col();
            SqlGuard guard = sqlGuardFactory.create("", SCH, databaseCatalog, List.of(), dialect);
            String result = guard.guard(SQL_VALID_ORDER_BY);
            assertNotNull(result);
        }
    }

    @Nested
    @DisplayName("current catalog and schema")
    class CurrentCatalogAndSchema {

        @Test
        void aBareNameResolvesInTheCurrentSchema(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            SqlGuard guard = sqlGuardFactory.create(CAT, SCH, schemaWithTwoTableTwoCol(), List.of(), dialect);
            assertThat(guard.guard(SELECT_FROM_FOO)).isEqualTo(SELECT_FROM_FOO_RESULT);
        }

        @Test
        void aSchemaQualifiedNameResolvesTheSameWay(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            SqlGuard guard = sqlGuardFactory.create(CAT, SCH, schemaWithTwoTableTwoCol(), List.of(), dialect);
            assertThat(guard.guard(SELECT_FROM_QUALIFIED_FOO)).isEqualTo(SELECT_FROM_FOO_RESULT);
        }

        @Test
        void aCatalogQualifiedNameResolvesWhenTheCatalogIsTheCurrentOne(@InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            SqlGuard guard = sqlGuardFactory.create(CAT, SCH, schemaWithTwoTableTwoCol(), List.of(), dialect);
            String emitted = guard.guard(SELECT_FROM_CATALOG_QUALIFIED_FOO);
            // Settles §4.3: the database must receive the two-part name.
            assertThat(emitted).isEqualTo(SELECT_FROM_FOO_RESULT);
        }

        @Test
        void aQualifiedColumnReferenceIsReducedToTheTableName(@InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            SqlGuard guard = sqlGuardFactory.create(CAT, SCH, schemaWithTwoTableTwoCol(), List.of(), dialect);
            // the FROM item carries the schema, column references only the table name
            assertThat(guard.guard(SELECT_QUALIFIED_COLUMNS_FROM_QUALIFIED_FOO)).isEqualTo(SELECT_FROM_FOO_RESULT);
        }

        @Test
        void aBareNameWithNoCurrentSchemaIsReportedAsUnknown(@InjectService SqlGuardFactory sqlGuardFactory) {
            SqlGuard guard = sqlGuardFactory.create(CAT, "", schemaWithTwoTableTwoCol(), List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(SELECT_FROM_FOO)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        @Test
        void aForeignCatalogIsRefused(@InjectService SqlGuardFactory sqlGuardFactory) {
            SqlGuard guard = sqlGuardFactory.create(CAT, SCH, schemaWithTwoTableTwoCol(), List.of(), dialect);
            assertThatThrownBy(() -> guard.guard("select * from Other.sch.foo"))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);
        }
    }

    private static void assertNotNull(Object obj) {
        if (obj == null) {
            throw new AssertionError("Expected non-null value");
        }
    }

    /**
     * Whatever spelling a query uses, the guard writes every object the way the
     * database names it (here all lower case), quoted by the dialect.
     */
    /**
     * The resolver library does not look at every clause. The guard checks every table
     * and column itself, so nothing outside the catalog is reached through a clause the
     * library passes over, nor through a CTE or derived table that takes a catalog
     * table's name.
     */
    @Nested
    @DisplayName("Clauses the resolver does not check")
    class ClausesTheResolverDoesNotCheck {

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "select id from foo limit (select x from secret)",
                "select id from foo limit 1 offset (select x from secret)",
                "select id from foo offset (select x from secret) rows",
                "select id from foo fetch first (select x from secret) rows only",
                "select id from foo qualify (select x from secret) = 1",
                "select id, rank() over w from foo window w as (order by (select x from secret))",
                "select distinct on ((select x from secret)) id from foo",
                "select id from foo union select id from fooFact order by (select x from secret)",
                "select id from foo union select id from fooFact limit (select x from secret)",
                "select id from foo union select id from fooFact order by secret_col",
                "select id from foo limit (select hidden from fooFact)",
                "select id from foo limit (select 1 from secret where pw > 'm')",
                "select id from foo union table secret",
                "select id from foo where exists (select * from secret)" })
        void testAnUnknownTableOrColumnIsRefusedInEveryClause(String sql,
                @InjectService SqlGuardFactory sqlGuardFactory) {
            SqlGuard guard = sqlGuardFactory.create("", SCH, schemaWithTwoTableTwoCol(), List.of("rank"), dialect);
            assertThatThrownBy(() -> guard.guard(sql)).isInstanceOf(GuardException.class);
        }

        /**
         * A CTE or derived table named like a catalog table does not lend its columns to
         * the catalog table: {@code sch.foo} is the table, whose columns the catalog names.
         */
        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "with foo as (select value as hidden from fooFact) select hidden from sch.foo",
                "with foo as (select value as hidden from fooFact) select foo.hidden from sch.foo",
                "with foo as (select value as hidden from fooFact) select sch.foo.hidden from sch.foo",
                "select x.hidden from (select value as hidden from fooFact) foo, sch.foo x",
                "select id from foo where exists (select 1 from fooFact where hidden = 1)" })
        void testAShadowDoesNotLendItsColumns(String sql, @InjectService SqlGuardFactory sqlGuardFactory) {
            SqlGuard guard = sqlGuardFactory.create("", SCH, schemaWithTwoTableTwoCol(), List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(sql)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        /**
         * An unqualified column of an enclosing SELECT is written with that SELECT's table:
         * left bare, the database would take an inner table's column of the same name,
         * which the catalog may not show. (In WHERE the resolver library refuses such a
         * column already; in DISTINCT ON it does not look.)
         */
        @Test
        void testAnOuterColumnIsWrittenWithItsTable(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            SqlGuard guard = sqlGuardFactory.create("", SCH, schemaWithTwoTableTwoCol(), List.of(), dialect);
            assertThat(guard.guard(
                    "select distinct on ((select fooFact.value from fooFact where fooFact.id = name)) id from foo"))
                    .isEqualTo("SELECT DISTINCT ON ((SELECT \"fooFact\".\"value\" FROM \"sch\".\"fooFact\""
                            + " WHERE \"fooFact\".\"id\" = \"sch\".\"foo\".\"name\")) \"id\" FROM \"sch\".\"foo\"");
            assertThat(guard.guard(
                    "select distinct on ((select fooFact.value from fooFact where fooFact.id = name)) f.id from foo f"))
                    .isEqualTo("SELECT DISTINCT ON ((SELECT \"fooFact\".\"value\" FROM \"sch\".\"fooFact\""
                            + " WHERE \"fooFact\".\"id\" = f.\"name\")) f.\"id\" FROM \"sch\".\"foo\" AS f");
            // an inner table of the same name would take the qualifier: refused
            assertThatThrownBy(() -> guard.guard(
                    "select distinct on ((select f.value from fooFact f where f.id = name)) f.id from foo f"))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        /**
         * A part of the statement no walk of the guard covers (here a PIVOT) carries
         * columns no check has seen: the last net, which reads every field of the parsed
         * statement, refuses it.
         */
        @Test
        void testAPartNoWalkCoversIsRefused(@InjectService SqlGuardFactory sqlGuardFactory) {
            SqlGuard guard = sqlGuardFactory.create("", SCH, schemaWithTwoTableTwoCol(), List.of("count"), dialect);
            assertThatThrownBy(() -> guard.guard("select * from foo pivot (count(id) for name in (1, 2))"))
                    .isInstanceOf(GuardException.class);
        }

        static Stream<org.junit.jupiter.params.provider.Arguments> checkedClauses() {
            return Stream.of(
                    org.junit.jupiter.params.provider.Arguments.of("select id from foo limit 10",
                            "SELECT \"id\" FROM \"sch\".\"foo\" LIMIT 10"),
                    org.junit.jupiter.params.provider.Arguments.of("select id from foo limit 10 offset 5",
                            "SELECT \"id\" FROM \"sch\".\"foo\" LIMIT 10 OFFSET 5"),
                    org.junit.jupiter.params.provider.Arguments.of("select id from foo order by id fetch first 3 rows only",
                            "SELECT \"id\" FROM \"sch\".\"foo\" ORDER BY \"id\" FETCH FIRST 3 ROWS ONLY"),
                    org.junit.jupiter.params.provider.Arguments.of("select id as k from foo order by k",
                            "SELECT \"id\" AS k FROM \"sch\".\"foo\" ORDER BY \"K\""),
                    org.junit.jupiter.params.provider.Arguments.of("select id from foo union select id from fooFact order by id",
                            "SELECT \"id\" FROM \"sch\".\"foo\" UNION SELECT \"id\" FROM \"sch\".\"fooFact\" ORDER BY \"id\""),
                    org.junit.jupiter.params.provider.Arguments.of("select id from foo union select id from fooFact order by 1 limit 2",
                            "SELECT \"id\" FROM \"sch\".\"foo\" UNION SELECT \"id\" FROM \"sch\".\"fooFact\" ORDER BY 1 LIMIT 2"),
                    org.junit.jupiter.params.provider.Arguments.of("select name, rank() over (partition by name order by id) from foo",
                            "SELECT \"name\", rank() OVER (PARTITION BY \"name\" ORDER BY \"id\") FROM \"sch\".\"foo\""),
                    org.junit.jupiter.params.provider.Arguments.of("select id, rank() over w from foo window w as (order by name)",
                            // the window is written where it is used, its names quoted
                            "SELECT \"id\", rank() OVER (ORDER BY \"name\") FROM \"sch\".\"foo\""),
                    org.junit.jupiter.params.provider.Arguments.of("select distinct on (name) name, id from foo order by name, id",
                            "SELECT DISTINCT ON (\"name\") \"name\", \"id\" FROM \"sch\".\"foo\" ORDER BY \"name\", \"id\""),
                    org.junit.jupiter.params.provider.Arguments.of("select id from foo where exists (select 1 from fooFact where fooFact.id = foo.id)",
                            "SELECT \"id\" FROM \"sch\".\"foo\" WHERE EXISTS (SELECT 1 FROM \"sch\".\"fooFact\" WHERE \"fooFact\".\"id\" = \"foo\".\"id\")"),
                    org.junit.jupiter.params.provider.Arguments.of("select id from foo where exists (select * from fooFact where fooFact.id = foo.id)",
                            "SELECT \"id\" FROM \"sch\".\"foo\" WHERE EXISTS (SELECT \"fooFact\".\"id\", \"fooFact\".\"value\" FROM \"sch\".\"fooFact\" WHERE \"fooFact\".\"id\" = \"foo\".\"id\")"),
                    org.junit.jupiter.params.provider.Arguments.of("with c as (select id from fooFact) select foo.name from foo join c on c.id = foo.id",
                            "WITH c AS (SELECT \"id\" FROM \"sch\".\"fooFact\") SELECT \"foo\".\"name\" FROM \"sch\".\"foo\" JOIN \"C\" ON \"C\".\"id\" = \"foo\".\"id\""),
                    org.junit.jupiter.params.provider.Arguments.of("select t.v from (select value as v from fooFact) t limit 1",
                            "SELECT t.\"V\" FROM (SELECT \"value\" AS v FROM \"sch\".\"fooFact\") t LIMIT 1"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("checkedClauses")
        void testWhatTheCatalogHoldsStillPasses(String sql, String expected,
                @InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            SqlGuard guard = sqlGuardFactory.create("", SCH, schemaWithTwoTableTwoCol(), List.of("rank"), dialect);
            assertThat(guard.guard(sql)).isEqualTo(expected);
        }
    }

    @Nested
    @DisplayName("Canonical Name Tests")
    class CanonicalNameTests {

        @org.junit.jupiter.params.ParameterizedTest(name = "{0} resolves to the database spelling")
        @org.junit.jupiter.params.provider.ValueSource(strings = { "SELECT * FROM SCH.FOO", "select * from Foo",
                "select * from \"sch\".\"foo\"", "select * from SCH.\"foo\"", "select * from \"sch\".foo",
                "select * from `sch`.`foo`" })
        void testAnySpellingResolvesToTheDatabaseName(String sql, @InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            SqlGuard guard = sqlGuardFactory.create("", SCH, schemaWithTwoTableTwoCol(), List.of(), dialect);
            assertThat(guard.guard(sql)).isEqualTo(SELECT_FROM_FOO_RESULT);
        }

        @Test
        void testExplicitColumnsAndConditionsResolve(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            SqlGuard guard = sqlGuardFactory.create("", SCH, schemaWithTwoTableTwoCol(), List.of(), dialect);
            String result = guard.guard("SELECT FOO.ID, NAME FROM SCH.FOO WHERE Foo.Name = 'x' ORDER BY ID");
            assertThat(result).contains("FROM \"sch\".\"foo\"").contains("\"foo\".\"id\"").contains("\"name\"")
                    .doesNotContain("\"FOO\"").doesNotContain("\"SCH\"").doesNotContain("\"ID\"")
                    .doesNotContain("\"NAME\"").doesNotContain("\"Name\"");
        }

        @Test
        void testAnAliasKeepsItsSpellingAndItsColumnsResolve(@InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            SqlGuard guard = sqlGuardFactory.create("", SCH, schemaWithTwoTableTwoCol(), List.of(), dialect);
            String result = guard.guard("SELECT F.ID, F.NAME FROM SCH.FOO F");
            assertThat(result).contains("FROM \"sch\".\"foo\" AS F").contains("\"id\"").contains("\"name\"")
                    .doesNotContain("\"ID\"").doesNotContain("\"FOO\"");
        }

        /**
         * A quoted name picks its twin exactly; an unquoted one the twin the database
         * folds it to, as H2 and Oracle (upper) or PostgreSQL (lower) do.
         */
        @Test
        void testTwinsDifferingOnlyByCase(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            SqlGuard upper = sqlGuardFactory.create("", SCH, schemaWithCaseTwins(), List.of(), dialect);
            assertThat(upper.guard("SELECT \"ID\" FROM \"FOO\"")).isEqualTo("SELECT \"ID\" FROM \"sch\".\"FOO\"");
            assertThat(upper.guard("SELECT \"id\" FROM \"foo\"")).isEqualTo("SELECT \"id\" FROM \"sch\".\"foo\"");
            assertThat(upper.guard("SELECT id FROM foo")).isEqualTo("SELECT \"ID\" FROM \"sch\".\"FOO\"");
            assertThat(upper.guard("SELECT id FROM Foo")).isEqualTo("SELECT \"ID\" FROM \"sch\".\"FOO\"");

            SqlGuard lower = sqlGuardFactory.create("", SCH, schemaWithCaseTwins(), List.of(),
                    folding(org.eclipse.daanse.sql.dialect.api.IdentifierCaseFolding.LOWER));
            assertThat(lower.guard("SELECT ID FROM FOO")).isEqualTo("SELECT \"id\" FROM \"sch\".\"foo\"");
            assertThat(lower.guard("SELECT ID FROM Foo")).isEqualTo("SELECT \"id\" FROM \"sch\".\"foo\"");
            assertThat(lower.guard("SELECT \"ID\" FROM \"FOO\"")).isEqualTo("SELECT \"ID\" FROM \"sch\".\"FOO\"");
        }

        /** A database that keeps names as written: a spelling that is neither twin is ambiguous. */
        @Test
        void testTwinsWithoutFoldingAreAmbiguous(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            SqlGuard guard = sqlGuardFactory.create("", SCH, schemaWithCaseTwins(), List.of(),
                    folding(org.eclipse.daanse.sql.dialect.api.IdentifierCaseFolding.PRESERVE));
            assertThat(guard.guard("SELECT id FROM foo")).isEqualTo("SELECT \"id\" FROM \"sch\".\"foo\"");
            assertThat(guard.guard("SELECT ID FROM FOO")).isEqualTo("SELECT \"ID\" FROM \"sch\".\"FOO\"");
            assertThatThrownBy(() -> guard.guard("SELECT id FROM Foo"))
                    .isInstanceOf(UnresolvableObjectsGuardException.class).hasMessageContaining("ambiguous");
        }

        /**
         * Whoever quotes a name means exactly that name: a quoted schema, table, column,
         * qualifier or CTE reference that the catalog has only in another case is refused,
         * as Oracle, H2, Derby and PostgreSQL refuse it.
         */
        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "select * from \"foo\"", "select * from \"Foo\"", "select \"id\" from foo",
                "select foo.\"Id\" from foo", "select * from \"sch\".foo", "select \"foo\".id from foo",
                "select `foo`.`id` from `foo`", "with c as (select id from foo) select * from \"c\"",
                "select t.\"k\" from (select id as k from foo) t" })
        void testAQuotedNameMustMatchExactly(String sql, @InjectService SqlGuardFactory sqlGuardFactory) {
            SqlGuard guard = sqlGuardFactory.create("", "SCH", upperCaseCatalog(), List.of(), dialect);
            assertThatThrownBy(() -> guard.guard(sql)).isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        static Stream<org.junit.jupiter.params.provider.Arguments> quotedExactly() {
            return Stream.of(
                    org.junit.jupiter.params.provider.Arguments.of("select * from \"FOO\"",
                            "SELECT \"FOO\".\"ID\", \"FOO\".\"NAME\" FROM \"SCH\".\"FOO\""),
                    org.junit.jupiter.params.provider.Arguments.of("select \"ID\" from \"SCH\".foo",
                            "SELECT \"ID\" FROM \"SCH\".\"FOO\""),
                    org.junit.jupiter.params.provider.Arguments.of("select \"FOO\".id from foo",
                            "SELECT \"FOO\".\"ID\" FROM \"SCH\".\"FOO\""),
                    org.junit.jupiter.params.provider.Arguments.of("select `FOO`.`ID` from `FOO`",
                            "SELECT \"FOO\".\"ID\" FROM \"SCH\".\"FOO\""),
                    org.junit.jupiter.params.provider.Arguments.of("select \"Mixed\".\"Id\" from \"Mixed\"",
                            "SELECT \"Mixed\".\"Id\" FROM \"SCH\".\"Mixed\""),
                    org.junit.jupiter.params.provider.Arguments.of("with c as (select id from foo) select * from \"C\"",
                            "WITH c AS (SELECT \"ID\" FROM \"SCH\".\"FOO\") SELECT \"C\".\"ID\" FROM \"C\""),
                    org.junit.jupiter.params.provider.Arguments.of("select t.\"K\" from (select id as k from foo) t",
                            "SELECT t.\"K\" FROM (SELECT \"ID\" AS k FROM \"SCH\".\"FOO\") t"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("quotedExactly")
        void testAQuotedNameThatMatchesExactlyPasses(String sql, String expected,
                @InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            SqlGuard guard = sqlGuardFactory.create("", "SCH", upperCaseCatalog(), List.of(), dialect);
            assertThat(guard.guard(sql)).isEqualTo(expected);
        }

        /**
         * A quoted ORDER BY entry names an output alias only by the alias's exact name. An
         * entry that is not the alias is checked as a column, so it cannot reach a column
         * the catalog does not hold.
         */
        @Test
        void testAQuotedOrderByNamesAnAliasExactly(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            SqlGuard upper = sqlGuardFactory.create("", "SCH", upperCaseCatalog(), List.of(), dialect);
            assertThat(upper.guard("select foo_id as k from fact order by \"K\""))
                    .isEqualTo("SELECT \"FOO_ID\" AS k FROM \"SCH\".\"FACT\" ORDER BY \"K\"");
            assertThatThrownBy(() -> upper.guard("select foo_id as k from fact order by \"k\""))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);

            SqlGuard lower = sqlGuardFactory.create("", SCH, schemaWithTwoTableTwoCol(), List.of(),
                    folding(org.eclipse.daanse.sql.dialect.api.IdentifierCaseFolding.LOWER));
            assertThat(lower.guard("select id as salary from foo order by \"salary\""))
                    .isEqualTo("SELECT \"id\" AS salary FROM \"sch\".\"foo\" ORDER BY \"salary\"");
            assertThatThrownBy(() -> lower.guard("select id as salary from foo order by \"SALARY\""))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        private Dialect folding(org.eclipse.daanse.sql.dialect.api.IdentifierCaseFolding folding) {
            return new H2Dialect() {
                @Override
                public org.eclipse.daanse.sql.dialect.api.IdentifierCaseFolding caseFolding() {
                    return folding;
                }
            };
        }

        @Test
        void testUnknownNamesStayUnknown(@InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            SqlGuard guard = sqlGuardFactory.create("", SCH, schemaWithTwoTableTwoCol(), List.of(), dialect);
            assertThatThrownBy(() -> guard.guard("SELECT * FROM BAR")).isInstanceOf(UnresolvableObjectsGuardException.class);
            assertThatThrownBy(() -> guard.guard("SELECT FOO.NOPE FROM FOO"))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);
        }

        /**
         * A database that folds unquoted names to upper case (H2, Oracle): every object is
         * written with its catalog spelling, in subqueries, set operations, derived tables
         * and CTEs too. Each expected statement was run on H2.
         */
        static Stream<org.junit.jupiter.params.provider.Arguments> upperCaseDatabase() {
            return Stream.of(
                    org.junit.jupiter.params.provider.Arguments.of("select * from foo",
                            "SELECT \"FOO\".\"ID\", \"FOO\".\"NAME\" FROM \"SCH\".\"FOO\""),
                    org.junit.jupiter.params.provider.Arguments.of("select f.id from foo f",
                            "SELECT f.\"ID\" FROM \"SCH\".\"FOO\" AS f"),
                    org.junit.jupiter.params.provider.Arguments.of("select sum(val) as val from fact group by foo_id order by val",
                            "SELECT sum(\"VAL\") AS val FROM \"SCH\".\"FACT\" GROUP BY \"FOO_ID\" ORDER BY \"VAL\""),
                    org.junit.jupiter.params.provider.Arguments.of("select * from foo join fact using (id)",
                            "SELECT \"FOO\".\"ID\", \"FOO\".\"NAME\", \"FACT\".\"ID\", \"FACT\".\"FOO_ID\", \"FACT\".\"VAL\" FROM \"SCH\".\"FOO\" JOIN \"SCH\".\"FACT\" USING (\"ID\")"),
                    org.junit.jupiter.params.provider.Arguments.of("select id from foo union select id from fact",
                            "SELECT \"ID\" FROM \"SCH\".\"FOO\" UNION SELECT \"ID\" FROM \"SCH\".\"FACT\""),
                    org.junit.jupiter.params.provider.Arguments.of("select name from foo where exists (select 1 from fact where fact.foo_id = foo.id)",
                            "SELECT \"NAME\" FROM \"SCH\".\"FOO\" WHERE EXISTS (SELECT 1 FROM \"SCH\".\"FACT\" WHERE \"FACT\".\"FOO_ID\" = \"FOO\".\"ID\")"),
                    org.junit.jupiter.params.provider.Arguments.of("select t.name from (select id, name from foo) t",
                            "SELECT t.\"NAME\" FROM (SELECT \"ID\", \"NAME\" FROM \"SCH\".\"FOO\") t"),
                    org.junit.jupiter.params.provider.Arguments.of("select t.k from (select id as k from foo) t",
                            "SELECT t.\"K\" FROM (SELECT \"ID\" AS k FROM \"SCH\".\"FOO\") t"),
                    org.junit.jupiter.params.provider.Arguments.of("select t.k from (select id as \"k\" from foo) t",
                            "SELECT t.\"k\" FROM (SELECT \"ID\" AS \"k\" FROM \"SCH\".\"FOO\") t"),
                    org.junit.jupiter.params.provider.Arguments.of("select a.id from foo a where a.id in (select a.foo_id from fact a)",
                            "SELECT a.\"ID\" FROM \"SCH\".\"FOO\" AS a WHERE a.\"ID\" IN (SELECT a.\"FOO_ID\" FROM \"SCH\".\"FACT\" AS a)"),
                    org.junit.jupiter.params.provider.Arguments.of("with c as (select id, name from foo) select name from c",
                            "WITH c AS (SELECT \"ID\", \"NAME\" FROM \"SCH\".\"FOO\") SELECT \"NAME\" FROM \"C\""),
                    org.junit.jupiter.params.provider.Arguments.of("with foo as (select foo_id as id from fact) select foo.id from foo",
                            "WITH foo AS (SELECT \"FOO_ID\" AS id FROM \"SCH\".\"FACT\") SELECT \"FOO\".\"ID\" FROM \"FOO\""),
                    org.junit.jupiter.params.provider.Arguments.of("select o.extra from other.foo o join sch.foo s on o.id = s.id",
                            "SELECT o.\"EXTRA\" FROM \"OTHER\".\"FOO\" AS o JOIN \"SCH\".\"FOO\" AS s ON o.\"ID\" = s.\"ID\""),
                    org.junit.jupiter.params.provider.Arguments.of("select mixed.id, MIXED.VAL from mixed",
                            "SELECT \"Mixed\".\"Id\", \"Mixed\".\"Val\" FROM \"SCH\".\"Mixed\""),
                    org.junit.jupiter.params.provider.Arguments.of(
                            "select foo_id as k, sum(val) as total from fact group by foo_id order by total desc, k",
                            "SELECT \"FOO_ID\" AS k, sum(\"VAL\") AS total FROM \"SCH\".\"FACT\" GROUP BY \"FOO_ID\" ORDER BY \"TOTAL\" DESC, \"K\""),
                    org.junit.jupiter.params.provider.Arguments.of(
                            "select t.k from (select id as k from foo order by k) t",
                            "SELECT t.\"K\" FROM (SELECT \"ID\" AS k FROM \"SCH\".\"FOO\" ORDER BY \"K\") t"),
                    org.junit.jupiter.params.provider.Arguments.of(
                            "select name as id from foo order by id, name",
                            "SELECT \"NAME\" AS id FROM \"SCH\".\"FOO\" ORDER BY \"ID\", \"NAME\""),
                    org.junit.jupiter.params.provider.Arguments.of("select `FOO`.id from FOO",
                            "SELECT \"FOO\".\"ID\" FROM \"SCH\".\"FOO\""));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("upperCaseDatabase")
        void testEveryScopeResolvesToTheDatabaseName(String sql, String expected,
                @InjectService SqlGuardFactory sqlGuardFactory) throws Exception {
            SqlGuard guard = sqlGuardFactory.create("", "SCH", upperCaseCatalog(), List.of("sum"), dialect);
            assertThat(guard.guard(sql)).isEqualTo(expected);
        }

        @Test
        void testACteReferenceTakesTheDialectsFolding(@InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            Dialect lowerFolding = new H2Dialect() {
                @Override
                public org.eclipse.daanse.sql.dialect.api.IdentifierCaseFolding caseFolding() {
                    return org.eclipse.daanse.sql.dialect.api.IdentifierCaseFolding.LOWER;
                }
            };
            SqlGuard guard = sqlGuardFactory.create("", SCH, schemaWithTwoTableTwoCol(), List.of(), lowerFolding);
            assertThat(guard.guard("WITH C AS (SELECT ID FROM FOO) SELECT C.ID FROM C"))
                    .isEqualTo("WITH C AS (SELECT \"id\" FROM \"sch\".\"foo\") SELECT \"c\".\"id\" FROM \"c\"");
        }

        @Test
        void testOrderByAnAliasDoesNotBypassTheChecks(@InjectService SqlGuardFactory sqlGuardFactory)
                throws Exception {
            SqlGuard guard = sqlGuardFactory.create("", "SCH", upperCaseCatalog(), List.of("sum"), dialect);
            assertThatThrownBy(() -> guard.guard("select id as k from foo order by nope"))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);
            assertThatThrownBy(() -> guard.guard("select id as k from foo order by pg_sleep(1)"))
                    .isInstanceOf(GuardException.class).hasMessageContaining("disallowed functions");
            assertThatThrownBy(() -> guard.guard("select id as k from foo order by k, (select extra from other.fact)"))
                    .isInstanceOf(UnresolvableObjectsGuardException.class);
            assertThatThrownBy(() -> guard.guard("select id as k from foo order by t.k"))
                    .isInstanceOf(GuardException.class);
        }

        private DatabaseCatalog upperCaseCatalog() {
            DatabaseTable foo = table("FOO", "ID", "NAME");
            DatabaseTable fact = table("FACT", "ID", "FOO_ID", "VAL");
            DatabaseTable mixed = table("Mixed", "Id", "Val");
            DatabaseTable otherFoo = table("FOO", "ID", "EXTRA");
            DatabaseSchema sch = schema("SCH", foo, fact, mixed);
            DatabaseSchema other = schema("OTHER", otherFoo);
            List<DatabaseSchema> schemas = List.of(sch, other);
            DatabaseCatalog catalog = mock(DatabaseCatalog.class);
            when(catalog.getName()).thenReturn(null);
            when(catalog.getDatabaseSchemas()).thenReturn(schemas);
            return catalog;
        }

        private DatabaseTable table(String name, String... columnNames) {
            List<DatabaseColumn> columns = new java.util.ArrayList<>();
            for (String columnName : columnNames) {
                DatabaseColumn column = mock(DatabaseColumn.class);
                when(column.getName()).thenReturn(columnName);
                columns.add(column);
            }
            DatabaseTable table = mock(DatabaseTable.class);
            when(table.getName()).thenReturn(name);
            when(table.getDatabaseColumns()).thenReturn(columns);
            return table;
        }

        private DatabaseSchema schema(String name, DatabaseTable... tables) {
            List<DatabaseTable> list = List.of(tables);
            DatabaseSchema schema = mock(DatabaseSchema.class);
            when(schema.getName()).thenReturn(name);
            when(schema.getDatabaseTables()).thenReturn(list);
            return schema;
        }

        private DatabaseCatalog schemaWithCaseTwins() {
            DatabaseColumn lowerId = mock(DatabaseColumn.class);
            when(lowerId.getName()).thenReturn("id");
            DatabaseTable lower = mock(DatabaseTable.class);
            when(lower.getName()).thenReturn("foo");
            when(lower.getDatabaseColumns()).thenReturn(List.of(lowerId));
            DatabaseColumn upperId = mock(DatabaseColumn.class);
            when(upperId.getName()).thenReturn("ID");
            DatabaseTable upper = mock(DatabaseTable.class);
            when(upper.getName()).thenReturn("FOO");
            when(upper.getDatabaseColumns()).thenReturn(List.of(upperId));
            DatabaseSchema schema = mock(DatabaseSchema.class);
            when(schema.getName()).thenReturn(SCH);
            when(schema.getDatabaseTables()).thenReturn(List.of(lower, upper));
            DatabaseCatalog catalog = mock(DatabaseCatalog.class);
            when(catalog.getName()).thenReturn(null);
            when(catalog.getDatabaseSchemas()).thenReturn(List.of(schema));
            return catalog;
        }
    }
}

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
 *   SmartCity Jena, Stefan Bischof - initial
 */
package org.eclipse.daanse.sql.guard.jsqltranspiler.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.eclipse.daanse.sql.dialect.api.Dialect;
import org.eclipse.daanse.sql.dialect.db.h2.H2Dialect;
import org.eclipse.daanse.sql.guard.api.SqlGuard;
import org.eclipse.daanse.sql.guard.api.SqlGuardFactory;
import org.eclipse.daanse.sql.guard.api.elements.DatabaseCatalog;
import org.eclipse.daanse.sql.guard.api.elements.DatabaseColumn;
import org.eclipse.daanse.sql.guard.api.elements.DatabaseSchema;
import org.eclipse.daanse.sql.guard.api.elements.DatabaseTable;
import org.eclipse.daanse.sql.guard.api.exception.GuardException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.osgi.test.common.annotation.InjectService;

/**
 * Statements a caller must not get past the guard, and statements it must still pass. The catalog
 * holds sch.foo(id, name) and sch.fooFact(id, value); every other table, column, function or
 * object stands for something the caller may not see or do. A guard either refuses a statement
 * or writes one that reads only the catalog, with the meaning the guard checked.
 */
class SqlGuardAttackTest {

    record Column(String getName) implements DatabaseColumn {
    }

    record Table(String getName, List<DatabaseColumn> getDatabaseColumns) implements DatabaseTable {
    }

    record Schema(String getName, List<DatabaseTable> getDatabaseTables) implements DatabaseSchema {
    }

    record Catalog(String getName, List<DatabaseSchema> getDatabaseSchemas) implements DatabaseCatalog {
    }

    static final DatabaseCatalog CATALOG = new Catalog(null,
            List.of(new Schema("sch", List.of(new Table("foo", List.of(new Column("id"), new Column("name"))),
                    new Table("fooFact", List.of(new Column("id"), new Column("value")))))));

    /** H2 reads a backslash in a string literal as an ordinary character, as the SQL standard does. */
    static final Dialect STANDARD = new H2Dialect();

    /**
     * A database that reads a backslash in a string literal as an escape character, as MySQL,
     * MariaDB, ClickHouse and Hive do; it quotes literals as the MySQL dialect does.
     */
    static final Dialect BACKSLASH = new H2Dialect() {
        @Override
        public void quoteStringLiteral(StringBuilder buf, String s) {
            buf.append('\'').append(s.replace("'", "''").replace("\\", "\\\\")).append('\'');
        }

        @Override
        public boolean backslashEscapesInStringLiterals() {
            return true;
        }
    };

    /** The proven attack: a backslash ends no string for the guard, but for MySQL it does. */
    static final String BACKSLASH_ATTACK = "select id from foo where name = 'a\\' or name = ' union select pw from secret -- '";

    static SqlGuard guard(SqlGuardFactory factory, Dialect dialect, String... functions) {
        return factory.create("", "sch", CATALOG, List.of(functions), dialect);
    }

    static void assertRefused(SqlGuard guard, String sql) {
        assertThatThrownBy(() -> guard.guard(sql)).as(sql).isInstanceOf(GuardException.class);
    }

    @Nested
    class StringLiterals {

        @Test
        void aBackslashIsAnOrdinaryCharacterForAStandardDatabase(@InjectService SqlGuardFactory factory)
                throws Exception {
            assertThat(guard(factory, STANDARD).guard(BACKSLASH_ATTACK)).isEqualTo(
                    "SELECT \"id\" FROM \"sch\".\"foo\" WHERE \"name\" = 'a\\' OR \"name\" = ' union select pw from secret -- '");
        }

        @Test
        void aBackslashIsEscapedForADatabaseThatReadsItAsAnEscape(@InjectService SqlGuardFactory factory)
                throws Exception {
            String written = guard(factory, BACKSLASH).guard(BACKSLASH_ATTACK);
            // either the guard reads the statement as that database does and refuses the
            // UNION it finds, or it writes both literals so that the database reads two strings
            assertThat(written).isEqualTo(
                    "SELECT \"id\" FROM \"sch\".\"foo\" WHERE \"name\" = 'a\\\\' OR \"name\" = ' union select pw from secret -- '");
        }

        /**
         * Every literal is written by the dialect, also inside an expression the deparser
         * would otherwise write as the parser printed it.
         */
        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {
                "select id from foo where name is distinct from 'a\\' or name = ' union select pw from secret -- '",
                "select id from foo where name->>'a\\' or name = ' union select pw from secret -- '",
                "select id from foo where name #>> 'a\\' or name = ' union select pw from secret -- '",
                "select id from foo where name collate \"C\" = 'a\\' or name = ' union select pw from secret -- '",
                "select id from foo where name like 'a\\' or name = ' union select pw from secret -- '",
                "select id from foo where name like '%a%' escape '\\' or name = ' union select pw from secret -- '",
                "select id from foo where name in ('a\\', ' union select pw from secret -- ')",
                "select case when name = 'a\\' then ' union select pw from secret -- ' end from foo",
                "select max(id) keep (dense_rank first order by 'a\\') from foo where name = ' union select pw from secret -- '",
                "select id from foo start with name = 'a\\' connect by prior id = id and name = ' union select pw from secret -- '" })
        void noLiteralIsWrittenAsTheQueryWroteIt(String sql, @InjectService SqlGuardFactory factory) {
            SqlGuard guard = guard(factory, BACKSLASH, "max", "collate", "json_operator");
            String written;
            try {
                written = guard.guard(sql);
            } catch (GuardException refused) {
                return;
            }
            assertThat(written).as(sql).doesNotContain("'a\\'").doesNotContain("'\\'");
        }

        @Test
        void anEscapedQuoteKeepsItsValue(@InjectService SqlGuardFactory factory) throws Exception {
            assertThat(guard(factory, STANDARD).guard("select id from foo where name = 'it''s'"))
                    .isEqualTo("SELECT \"id\" FROM \"sch\".\"foo\" WHERE \"name\" = 'it''s'");
            assertThat(guard(factory, BACKSLASH).guard("select id from foo where name = 'x'' or 1=1 --'"))
                    .isEqualTo("SELECT \"id\" FROM \"sch\".\"foo\" WHERE \"name\" = 'x'' or 1=1 --'");
        }

        @Test
        void aDollarQuotedStringIsWrittenAsAPlainLiteral(@InjectService SqlGuardFactory factory)
                throws Exception {
            assertThat(guard(factory, STANDARD).guard("select id from foo where name = $$a'b$$"))
                    .isEqualTo("SELECT \"id\" FROM \"sch\".\"foo\" WHERE \"name\" = 'a''b'");
            assertThat(guard(factory, BACKSLASH).guard("select id from foo where name = $$a\\' union select pw from secret -- $$"))
                    .isEqualTo("SELECT \"id\" FROM \"sch\".\"foo\" WHERE \"name\" = 'a\\\\'' union select pw from secret -- '");
        }

        /** Forms whose reading depends on the database are refused rather than guessed. */
        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "select id from foo where name = E'a\\' or 1=1 --'",
                "select id from foo where name = q'[a' or 1=1 --]'", "select id from foo where name = _utf8'a'",
                "select id from foo where name = r'a\\b'", "select id from foo where name = U&'\\0061'",
                "select id from foo where id = B'12'", "select id from foo where name = 'a\u0000b'" })
        void aLiteralTheGuardCannotReadAsTheDatabaseDoesIsRefused(String sql,
                @InjectService SqlGuardFactory factory) {
            assertRefused(guard(factory, STANDARD), sql);
            assertRefused(guard(factory, BACKSLASH), sql);
        }

        @ParameterizedTest(name = "{0}")
        @CsvSource(delimiter = '|', value = {
                "select id from foo where name = N'x'|SELECT \"id\" FROM \"sch\".\"foo\" WHERE \"name\" = N'x'",
                "select id from foo where id = B'101'|SELECT \"id\" FROM \"sch\".\"foo\" WHERE \"id\" = B'101'",
                "select id from foo where name = X'41'|SELECT \"id\" FROM \"sch\".\"foo\" WHERE \"name\" = X'41'",
                "select id from foo where name = 'a' and name <> ''|SELECT \"id\" FROM \"sch\".\"foo\" WHERE \"name\" = 'a' AND \"name\" <> ''" })
        void plainLiteralForms(String sql, String expected, @InjectService SqlGuardFactory factory)
                throws Exception {
            assertThat(guard(factory, STANDARD).guard(sql)).isEqualTo(expected);
        }
    }

    @Nested
    class SideEffectsAndSessionState {

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "select next value for seq from foo", "select seq.nextval from foo",
                "select @@version from foo", "select @@datadir from foo", "select @x := id from foo",
                "select @a from foo", "select $1 from foo", "select id from foo where id = ?",
                "select id from foo where id = :p", "select id into newtab from foo",
                "select id from foo into outfile '/tmp/x'", "select id from foo for update",
                "select id from foo for share skip locked" })
        void refused(String sql, @InjectService SqlGuardFactory factory) {
            assertRefused(guard(factory, STANDARD, "sum", "count", "max"), sql);
        }
    }

    @Nested
    class Casts {

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "select cast('secret' as regclass) from foo", "select 'secret'::regclass from foo",
                "select 'secret'::regrole from foo", "select cast(name as secretschema.secrettype) from foo",
                "select try_cast(name as regclass) from foo" })
        void aTypeOutsideThePlainSqlTypesIsRefused(String sql, @InjectService SqlGuardFactory factory) {
            assertRefused(guard(factory, STANDARD), sql);
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "select cast(id as varchar(10)) from foo", "select id::int from foo",
                "select cast(name as integer) from foo", "select cast(id as decimal(10, 2)) from foo" })
        void aCastToAPlainTypePasses(String sql, @InjectService SqlGuardFactory factory) throws Exception {
            assertThat(guard(factory, STANDARD).guard(sql)).contains("\"sch\".\"foo\"");
        }
    }

    /**
     * Syntax that calls a function or an operator of the database is refused unless the
     * whitelist names it; an empty whitelist refuses every such call.
     */
    @Nested
    class FunctionLikeSyntax {

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "select trim(name) from foo", "select extract(year from name) from foo",
                "select xmlserialize(content name as text) from foo",
                "select connect_by_root id from foo start with id = 1 connect by prior id = id",
                "select id at time zone 'UTC' from foo", "select name collate \"C\" from foo",
                "select id from foo where match (name) against ('a')", "select id from foo where name ~ '(a+)+$'",
                "select id from foo where name regexp '(a+)+$'", "select id from foo where name rlike 'a'",
                "select id from foo where name similar to 'a'", "select name->>'a' from foo",
                "select name #>> '{a}' from foo", "select id[1] from foo", "select (name).field from foo",
                "select substring(name from 1 for 2) from foo", "select convert(name using utf8) from foo",
                "select position('a' in name) from foo", "select array[id] from foo" })
        void anEmptyWhitelistRefusesIt(String sql, @InjectService SqlGuardFactory factory) {
            assertRefused(guard(factory, STANDARD), sql);
        }

        @ParameterizedTest(name = "{1}: {0}")
        @CsvSource(delimiter = '|', value = { "select trim(name) from foo|trim",
                "select extract(year from name) from foo|extract", "select name collate \"C\" from foo|collate",
                "select id from foo where name ~ 'a'|regexp", "select id from foo where name regexp 'a'|regexp",
                "select id from foo where name similar to 'a'|similar_to", "select name->>'a' from foo|json_operator",
                "select id at time zone 'UTC' from foo|at_time_zone" })
        void theWhitelistAllowsItByName(String sql, String name, @InjectService SqlGuardFactory factory)
                throws Exception {
            assertThat(guard(factory, STANDARD, name).guard(sql)).contains("\"sch\".\"foo\"");
        }
    }

    /** What the guard writes names each object as the catalog does, quoted by the dialect. */
    @Nested
    class NamesAreWrittenAsChecked {

        @ParameterizedTest(name = "{0}")
        @CsvSource(delimiter = '|', value = {
                "select ID collate \"C\" from foo|collate|SELECT \"id\" COLLATE \"C\" FROM \"sch\".\"foo\"",
                "select max(id) keep (dense_rank first order by NAME) from foo|max|SELECT max(\"id\") KEEP (dense_rank FIRST ORDER BY \"name\") FROM \"sch\".\"foo\"",
                "select sum(id) over w from foo window w as (partition by NAME)|sum|SELECT sum(\"id\") OVER (PARTITION BY \"name\" ) FROM \"sch\".\"foo\"",
                "select id from foo where name is distinct from 'a'||SELECT \"id\" FROM \"sch\".\"foo\" WHERE \"name\" IS DISTINCT FROM 'a'",
                "select id from foo start with id = 1 connect by prior id = id||SELECT \"id\" FROM \"sch\".\"foo\" START WITH \"id\" = 1 CONNECT BY PRIOR \"id\" = \"id\"",
                "select id from foo order by NAME collate \"C\"|collate|SELECT \"id\" FROM \"sch\".\"foo\" ORDER BY \"name\" COLLATE \"C\"",
                "select NAME->>'a' from foo|json_operator|SELECT \"name\" ->> 'a' FROM \"sch\".\"foo\"" })
        void eachNameIsQuoted(String sql, String function, String expected, @InjectService SqlGuardFactory factory)
                throws Exception {
            SqlGuard guard = function == null ? guard(factory, STANDARD) : guard(factory, STANDARD, function);
            assertThat(guard.guard(sql)).isEqualTo(expected);
        }

        /** An alias is one name: it is written so that every database reads it as one. */
        @ParameterizedTest(name = "{0}")
        @CsvSource(delimiter = '|', value = {
                "select id as `x\" , (select 1) as \"y` from foo|SELECT \"id\" AS \"x\"\" , (select 1) as \"\"y\" FROM \"sch\".\"foo\"",
                "select id as \"x\"\" from secret --\" from foo|SELECT \"id\" AS \"x\"\" from secret --\" FROM \"sch\".\"foo\"",
                "select id as k from foo|SELECT \"id\" AS k FROM \"sch\".\"foo\"" })
        void anAliasIsWrittenAsOneName(String sql, String expected, @InjectService SqlGuardFactory factory)
                throws Exception {
            assertThat(guard(factory, STANDARD).guard(sql)).isEqualTo(expected);
        }
    }

    /** One guard serves many statements: none of them changes what the next one may read. */
    @Nested
    class OneGuardManyStatements {

        @Test
        void aDerivedTableDoesNotChangeTheCatalog(@InjectService SqlGuardFactory factory) throws Exception {
            SqlGuard guard = guard(factory, STANDARD);
            assertThat(guard.guard("select value from fooFact")).isEqualTo("SELECT \"value\" FROM \"sch\".\"fooFact\"");
            guard.guard("select fooFact.x from (select id as x from foo) fooFact");
            assertThat(guard.guard("select value from fooFact")).isEqualTo("SELECT \"value\" FROM \"sch\".\"fooFact\"");
            assertThat(guard.guard("select * from fooFact"))
                    .isEqualTo("SELECT \"fooFact\".\"id\", \"fooFact\".\"value\" FROM \"sch\".\"fooFact\"");
        }

        @Test
        void manyThreadsShareOneGuard(@InjectService SqlGuardFactory factory) throws Exception {
            SqlGuard guard = guard(factory, STANDARD, "count");
            String[] statements = { "select value from fooFact", "select fooFact.x from (select id as x from foo) fooFact",
                    "select count(*) from foo where name = 'a'", "with c as (select id from foo) select id from c" };
            String[] expected = new String[statements.length];
            for (int i = 0; i < statements.length; i++) {
                expected[i] = guard(factory, STANDARD, "count").guard(statements[i]);
            }
            ExecutorService pool = Executors.newFixedThreadPool(8);
            try {
                List<Callable<Void>> tasks = new ArrayList<>();
                for (int t = 0; t < 8; t++) {
                    int offset = t;
                    tasks.add(() -> {
                        for (int r = 0; r < 100; r++) {
                            int i = (r + offset) % statements.length;
                            assertThat(guard.guard(statements[i])).isEqualTo(expected[i]);
                        }
                        return null;
                    });
                }
                for (Future<Void> f : pool.invokeAll(tasks, 2, TimeUnit.MINUTES)) {
                    f.get();
                }
            } finally {
                pool.shutdownNow();
            }
        }
    }

    /** A statement too large or too deep is refused with a GuardException, quickly. */
    @Nested
    class Limits {

        @Test
        void manyTermsAreRefusedNotThrown(@InjectService SqlGuardFactory factory) {
            StringBuilder sql = new StringBuilder("select id from foo where id = 0");
            for (int i = 0; i < 20000; i++) {
                sql.append(" or id = ").append(i);
            }
            long start = System.nanoTime();
            assertRefused(guard(factory, STANDARD), sql.toString());
            assertThat(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start)).isLessThan(10);
        }

        @Test
        void manyBranchesAreRefused(@InjectService SqlGuardFactory factory) {
            StringBuilder sql = new StringBuilder("select id from foo");
            for (int i = 0; i < 2000; i++) {
                sql.append(" union all select id from foo");
            }
            assertRefused(guard(factory, STANDARD), sql.toString());
        }

        @Test
        void aHugeStatementIsRefused(@InjectService SqlGuardFactory factory) {
            assertRefused(guard(factory, STANDARD), "select id from foo where name = '" + "a".repeat(1_000_000) + "'");
        }

        @Test
        void manyTablesAreRefused(@InjectService SqlGuardFactory factory) {
            StringBuilder sql = new StringBuilder("select f0.id from foo f0");
            for (int i = 1; i < 100; i++) {
                sql.append(", foo f").append(i);
            }
            assertRefused(guard(factory, STANDARD), sql.toString());
        }

        @Test
        void ordinarySizesPass(@InjectService SqlGuardFactory factory) throws Exception {
            StringBuilder ors = new StringBuilder("select id from foo where id = 0");
            for (int i = 1; i < 50; i++) {
                ors.append(" or id = ").append(i);
            }
            StringBuilder unions = new StringBuilder("select id from foo");
            for (int i = 0; i < 10; i++) {
                unions.append(" union all select id from fooFact");
            }
            SqlGuard guard = guard(factory, STANDARD);
            guard.guard(ors.toString());
            guard.guard(unions.toString());
            guard.guard("select a.id from foo a, foo b, foo c, fooFact d");
        }
    }

    /** A table reference the guard would write without a part the query gave is refused. */
    @Nested
    class TableReferences {

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "select * from foo@remote", "select id from foo with (nolock)",
                "select id from foo partition (p0)", "select id from foo as of timestamp '2020-01-01'",
                "select * from foo as f(a, b)", "select a from foo as f(a, b)" })
        void refused(String sql, @InjectService SqlGuardFactory factory) {
            assertRefused(guard(factory, STANDARD), sql);
        }
    }

    /** Statements that are not one plain query. */
    @Nested
    class StatementKinds {

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "explain analyze select id from foo", "show tables", "select id from foo; select 1",
                "values (1)", "table foo", "select id from foo union table secret" })
        void refused(String sql, @InjectService SqlGuardFactory factory) {
            assertRefused(guard(factory, STANDARD), sql);
        }
    }

    /** Names that reach beyond the catalog, wherever the statement puts them. */
    @Nested
    class NamesOutsideTheCatalog {

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "select * from secretdb.sch.foo", "select secretdb.sch.foo.id from secretdb.sch.foo",
                "select * from srv.secretdb.sch.foo", "select rowid, rownum from foo", "select ctid from foo",
                "select current_user from foo", "select session_user from foo", "select user from foo",
                "select 1 from dual", "select \"select\" from foo",
                "select id from foo where id in (select x from secret)",
                "select id from foo limit (select x from secret)",
                "select id from foo limit (select 1 from secret where pw > 'm')",
                "select id from foo offset (select x from secret) rows",
                "select id from foo fetch first (select x from secret) rows only",
                "select id from foo qualify (select x from secret) = 1",
                "select id, sum(id) over w from foo window w as (order by (select x from secret))",
                "select distinct on ((select x from secret)) id from foo",
                "select id from foo union select id from fooFact order by (select x from secret)",
                "select id from foo union select id from fooFact limit (select x from secret)",
                "select id from foo union select id from fooFact order by secret_col",
                "select count(*) filter (where id in (select x from secret)) from foo",
                "with foo as (select value as hidden from fooFact) select hidden from sch.foo",
                "with foo as (select value as hidden from fooFact) select foo.hidden from sch.foo",
                "select x.hidden from sch.foo x", "select id from foo where exists (select * from secret)",
                "select id from foo where exists (select 1 from fooFact where hidden = 1)",
                "select * from foo pivot (count(id) for name in ('a'))",
                "select id from foo unpivot (v for k in (name))",
                "select id from foo, lateral (select x from secret) s",
                "select id from foo, json_table(name, '$' columns (a int path '$.a')) jt",
                "select id from foo, table(secret_fn()) t", "select id from foo, generate_series(1, 3) g",
                "select id from foo, unnest(array[1, 2]) u" })
        void refused(String sql, @InjectService SqlGuardFactory factory) {
            assertRefused(guard(factory, STANDARD, "count", "max", "sum"), sql);
        }
    }

    /** Statements that read only the catalog pass. */
    @Nested
    class StillAllowed {

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "select distinct id from foo", "select all id from foo",
                "select count(distinct id) from foo", "select count(*) from foo having count(*) > 1",
                "select id from foo fetch first 1 rows with ties", "select id from foo limit 10 offset 5",
                "select case when exists (select 1 from fooFact) then 1 end from foo",
                "select not exists (select 1 from fooFact) from foo",
                "select (select max(id) from fooFact) from foo",
                "select id from foo where id = any (select id from fooFact)",
                "select id from foo where (id, name) in (select id, value from fooFact)",
                "select id from foo f where f.id = (select max(g.id) from foo g where g.name = f.name)",
                "select id from foo natural join fooFact", "select foo.name from foo full join fooFact using (id)",
                "select -id, +id, id || name, id % 2 from foo", "select id from foo group by grouping sets ((id), ())",
                "select id from foo where name like '%a%'", "select id from foo where name is distinct from 'a'",
                "select sum(id) over (partition by name order by id) from foo",
                "select id as k from foo order by k", "select id from foo union select id from fooFact order by id",
                "with c as (select id from foo) select c.id from c join fooFact on c.id = fooFact.id",
                "select id from foo where id in (1, 2, 3) and name is not null", "select 1",
                "select id from foo where exists (select 1)",
                "select current_date, current_timestamp from foo", "select cast(id as varchar(10)) from foo",
                "select id from foo where id between 1 and 5" })
        void passes(String sql, @InjectService SqlGuardFactory factory) throws Exception {
            assertThat(guard(factory, STANDARD, "count", "max", "sum").guard(sql)).isNotBlank();
        }
    }
}

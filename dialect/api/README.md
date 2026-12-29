# Daanse SQL Dialect API

The contract between code that needs SQL and a database that spells it: a `Dialect` hands out small generators
(quoting, paging, DDL, merge, and so on), one per concern, each with a plain default. Code that reads a database
as of one moment, in ranges, or by its size asks the dialect for these statements and names no database itself.

## Example

```java
Dialect dialect = DialectFactories.forConnection(connection).orElseThrow().createDialect(connection);

ConsistentReadGenerator moment = dialect.consistentReadGenerator();
ConsistentReadGenerator.Sharing sharing = moment.sharing();     // CONNECTIONS, STATEMENTS, ONE_CONNECTION or NONE
List<String> begin = moment.begin();                            // run first, auto-commit off
Optional<String> name = moment.momentQuery();                   // one row, one column: names the moment

ReadSplitGenerator splits = dialect.readSplitGenerator();
List<String> bounds = splits.rangesQueries(table, 8);           // queries for the bounds between 8 ranges
Optional<String> where = splits.range("t", lower, upper);       // lower inclusive, upper exclusive

Optional<String> size = dialect.tableStatisticsGenerator().estimateQuery(table);   // rows and bytes
```

## How it works

- `Dialect` is the entry point; `consistentReadGenerator()`, `readSplitGenerator()` and
  `tableStatisticsGenerator()` return a generator whose defaults say "not offered" (`Sharing.NONE`, no queries).
- `generator/ConsistentReadGenerator` says how a database holds one moment. `Sharing.CONNECTIONS`: further
  connections join the moment of the first (`join(moment)`). `Sharing.STATEMENTS`: every statement names the moment
  itself (`tableAt(table, moment)`); a source that cannot name it is read on the first connection.
  `Sharing.ONE_CONNECTION`: the moment holds on one connection, reads take turns. `Sharing.NONE`: no fixed moment.
  `begin()`, `momentQuery()`, `firstJoins()` and `end()` complete the picture.
- `generator/ReadSplitGenerator` cuts a table by where its rows are stored: `rangesQueries(table, parts)` gives the
  bounds, `range(reference, lower, upper)` the condition of one range. A database without storage ranges offers none.
- `generator/TableStatisticsGenerator.estimateQuery(table)` is one query of two numbers, rows and bytes, from the
  statistics of the database without scanning the table; a negative number is unknown.
- `DialectFactory` makes the dialect of one database. `supports(DialectInitData)` says whether the factory serves the
  database a snapshot describes, by product name and where needed by product version (default: false). More than one
  factory may serve a database; the lookup in `dialect/db/common` takes the one whose dialect extends the others'.

## Read on

- `src/main/java/org/eclipse/daanse/sql/dialect/api/generator/ConsistentReadGenerator.java`: the four kinds of
  sharing and the statements around them.
- `src/main/java/org/eclipse/daanse/sql/dialect/api/generator/ReadSplitGenerator.java`: the ranges contract.
- `src/main/java/org/eclipse/daanse/sql/dialect/api/DialectFactory.java`: `supports`.
- `dialect/db/postgresql/src/test/java/org/eclipse/daanse/sql/dialect/db/postgresql/PostgreSqlConsistentReadTest.java`,
  `dialect/db/oracle/src/test/java/org/eclipse/daanse/sql/dialect/db/oracle/OracleConsistentReadTest.java` and
  `dialect/db/duckdb/src/test/java/org/eclipse/daanse/sql/dialect/db/duckdb/DuckDbConsistentReadTest.java`: one
  implementation each of the three generators.

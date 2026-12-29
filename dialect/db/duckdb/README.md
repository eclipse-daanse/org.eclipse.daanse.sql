# Daanse SQL Dialect DuckDB

The DuckDB dialect. For reading, it names the moment of a transaction and reads table sizes from the catalog. DuckDB
cannot hand a moment to another connection, so reads of one moment take turns on one connection, each using all cores.

## Example

```java
DuckDbDialect dialect = new DuckDbDialect(DialectInitData.fromConnection(connection));

dialect.consistentReadGenerator().sharing();                            // Sharing.ONE_CONNECTION
dialect.consistentReadGenerator().momentQuery();                        // SELECT txid_current()
dialect.tableStatisticsGenerator().estimateQuery(new TableReference("sales"));
```

Code that does not know the database gets the dialect from `DialectFactories.forConnection(connection)`;
`DuckDbDialectFactory` supports a product name that contains `duckdb`.

## How it works

- **One moment.** A transaction sees the database as of its first statement. `Sharing.ONE_CONNECTION`: the first
  connection is the moment, further connections cannot join, so `ConsistentRead` runs the reads one after the other
  on it. `SELECT txid_current()` names the moment a read showed.
- **Ranges.** None: `readSplitGenerator()` offers no queries. A table is read whole, or cut by a whole-number key
  column where the reader names one; DuckDB parallelizes inside a statement.
- **Sizes.** `SELECT estimated_size, -1 FROM duckdb_tables() WHERE table_name = ...` (and `schema_name` where given):
  an estimate of the rows, no byte size.

## Rights

None beyond reading the tables; an embedded DuckDB has no further users.

## Read on

- `src/test/java/org/eclipse/daanse/sql/dialect/db/duckdb/DuckDbConsistentReadTest.java`: no ranges, the estimate
  names table and schema as literals.
- `jdbc/consistent/src/test/java/org/eclipse/daanse/sql/jdbc/consistent/ConsistentReadDuckDbTest.java`:
  the reads of one moment on one DuckDB, and `statementsNameTheMomentUntilTheReadChangesToOneConnection`, which
  shows with a stand-in generator how statements that name the moment give way to the first connection.
- `jdbc/extract/common/src/test/java/org/eclipse/daanse/sql/jdbc/extract/common/ExtractDuckDbTest.java`:
  a whole `Extract` over DuckDB, the schedules and the order of the result.

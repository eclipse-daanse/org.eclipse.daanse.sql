# Daanse SQL Dialect PostgreSQL

The PostgreSQL dialect. For reading, it holds one moment on several connections, cuts a table into page ranges and
reads the size of a table from the catalog. Everything needs only the right to read the tables.

## Example

```java
PostgreSqlDialect dialect = new PostgreSqlDialect(DialectInitData.fromConnection(connection));

dialect.consistentReadGenerator().sharing();                          // Sharing.CONNECTIONS
dialect.readSplitGenerator().rangesQueries(new TableReference("sales"), 8);   // page bounds, from 14 on
dialect.tableStatisticsGenerator().estimateQuery(new TableReference("sales")); // rows, bytes
```

Code that does not know the database gets the same dialect from `DialectFactories.forConnection(connection)`; the
factory `PostgreSqlDialectFactory` supports a product name that contains `postgresql`.

## How it works

- **One moment.** The first connection runs `SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY` and
  `SELECT pg_export_snapshot()`; the text it returns names the moment. Every further connection runs the same
  `SET TRANSACTION` and then `SET TRANSACTION SNAPSHOT '<name>'`, so all read the database as of one moment
  (exported snapshots exist since 9.2). `Sharing.CONNECTIONS`, reads run in parallel.
- **Ranges.** From version 14 a table is cut by `ctid`: the bounds are page numbers computed from
  `pg_relation_size` and `block_size`, one range is `t.ctid >= '(b,0)'::tid AND t.ctid < '(c,0)'::tid`, which
  PostgreSQL reads as a TID range scan that touches only its pages. Before 14 every range would scan the whole
  table, so none is offered and the table is read by a key or whole.
- **Sizes.** `reltuples` and `pg_relation_size` of `pg_class`; `reltuples` is -1 for a table never analysed, the size
  is exact.
- **Binary results.** `prepareRead` describes each part's statement and, where every column is of a type that
  keeps its value in the binary format (numbers, dates, times, text, `bytea`, `uuid`, `json`, ...), asks the driver
  for binary results, so the client parses no numbers or dates from text. A time with its zone or an array keeps
  the text format for the whole read. The driver setting is called by name: no compile dependency on the driver.

## Rights

- `SELECT` on the tables. The snapshot, the sizes and the page bounds need nothing more.
- Ranges apply to plain and materialized tables. A view, a foreign table or the parent of a partitioned table has no
  pages of its own and gives no bounds; it is read by a key or whole.

## Read on

- `src/test/java/org/eclipse/daanse/sql/dialect/db/postgresql/PostgreSqlConsistentReadTest.java`: the statements
  of the three generators, without a database.
- `jdbc/consistent/src/test/java/org/eclipse/daanse/sql/jdbc/consistent/ConsistentReadPostgreSqlTest.java`:
  reads on several connections all see the moment, also after a failed read.
- `jdbc/extract/common/src/test/java/org/eclipse/daanse/sql/jdbc/extract/common/ParallelExtractPostgreSqlTest.java`:
  tables cut by pages while a writer changes them; objects without pages read whole or by key.

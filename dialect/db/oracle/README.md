# Daanse SQL Dialect Oracle

The Oracle dialect. For reading, every table statement names one change number, a table is cut by `ROWID` ranges and
sizes come from the statistics a reading user sees. Nothing needs a grant of `SYS` or a DBA.

## Example

```java
OracleDialect dialect = new OracleDialect(DialectInitData.fromConnection(connection));

ConsistentReadGenerator moment = dialect.consistentReadGenerator();
moment.sharing();                         // Sharing.STATEMENTS
moment.begin();                           // SET TRANSACTION READ ONLY
moment.momentQuery();                     // SELECT TIMESTAMP_TO_SCN(SYSTIMESTAMP) FROM DUAL
moment.tableAt("sales", "1234567");       // sales AS OF SCN 1234567
```

Code that does not know the database gets the dialect from `DialectFactories.forConnection(connection)`;
`OracleDialectFactory` supports a product name that contains `oracle`.

## How it works

- **One moment.** The first connection starts a read-only transaction and reads a change number with
  `TIMESTAMP_TO_SCN(SYSTIMESTAMP)`, which needs no right and lies a few seconds behind the newest change. Every table
  statement of every connection then reads `<table> AS OF SCN <number>`: `Sharing.STATEMENTS`, in parallel.
- **When a statement cannot name it.** A statement that is not a read of one table, a table without the FLASHBACK
  grant (`ORA-41900`; `ORA-01031` before 23) or one created or changed in its definition after the change number
  (`ORA-01466`) cannot. The read then goes to the first connection, whose read-only transaction has held one moment
  since it began: still one moment, no parallel parts.
- **Ranges.** `ROWID` bounds from a row sample `SAMPLE (1)`; a table too small to give a sampled row is read whole.
  A range is `t.ROWID >= CHARTOROWID('..') AND t.ROWID < CHARTOROWID('..')`. Measured on 20 million rows in 13 ranges:
  the row sample gives ranges within 1% of each other in a quarter of a second; a block sample takes its blocks in
  clusters (2%: the largest range 2.9 times the mean). The extents with block numbers are only in `DBA_EXTENTS`,
  which a reading user does not see; a sample needs only the right to read the table.
- **Sizes.** Rows from `ALL_TABLES` (-1 for a table never analysed). Bytes: for a table of the connected user its
  `USER_SEGMENTS`, for another owner's table rows times average row length, -1 without statistics.

## Rights

| Table | Needs | Then |
| --- | --- | --- |
| the user's own | nothing beyond `CREATE SESSION` | read in parallel, ranges, as of the change number |
| another owner's | `SELECT`, granted by the owner | read on one connection in a read-only transaction |
| another owner's | `SELECT` and `GRANT FLASHBACK ON <table>` by the owner | read in parallel, as of the change number |

Names are written as the dictionary stores them (unquoted names in upper case). Measured on Oracle 11, 18, 21 (XE)
and 23 (Free) with a user that holds only `CREATE SESSION` and the grants of the table's owner.

## Read on

- `src/test/java/org/eclipse/daanse/sql/dialect/db/oracle/OracleConsistentReadTest.java`: the statements without a
  database: block then row sample, half-open ranges, `AS OF SCN`, no statement needing `SYS`.
- `jdbc/extract/common/src/test/java/org/eclipse/daanse/sql/jdbc/extract/common/ParallelExtractOracleTest.java`:
  the owner, a reader with `SELECT` only, the same reader after `GRANT FLASHBACK`, and a statement among the sources;
  `-Doracle.images=...` runs it on more than the default 23.
- `jdbc/extract/into/parquet/src/test/java/org/eclipse/daanse/sql/jdbc/extract/into/parquet/TypeTableOracleTest.java`:
  every column type through an Oracle extract.

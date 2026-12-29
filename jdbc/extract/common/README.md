# Daanse SQL JDBC Extract Common

Reads tables and statements of a database on one moment, cut into parallel parts, and hands the rows to a target as
column batches. Nothing here names a database or a file format: the moment, the storage ranges, the statistics and the
quoting come from the dialect, the files from an `into/*` module.

## Example

```java
LongAdder rows = new LongAdder();
ExtractTarget count = (source, part, columns) -> batch -> rows.add(batch.rows());   // a target is one lambda

Dialect dialect = DialectFactories.forProductName("PostgreSQL").orElseThrow().createDialect(dataSource);
ExtractResult result = Extract.from(dataSource, dialect)
        .table(new TableReference(Optional.of(new SchemaReference("shop")), "sales"))
        .table(TableRead.of(orders).columns("id", "amount").filter("amount > 0").keyColumn("id"))
        .statement("per_store", "SELECT store, sum(amount) FROM shop.sales GROUP BY store")
        .profile(ExtractProfile.recommended(16, 28, 64))
        .into(count)
        .run();
System.out.print(result.report());
```

## How it works

- `Extract` collects the sources (`TableRead` for a table with optional columns, filter and key column,
  `StatementRead` for any statement), the `ExtractProfile` and the `ExtractTarget`, and runs them.
- `ConsistentRead` (module `jdbc/consistent`) opens the connections on one moment as the dialect's
  `consistentReadGenerator()` says. `ParallelExtract.placeOnTheMoment` puts every source on it; where one cannot be
  (a statement, or a table the database refuses to read as of the moment) the whole read goes to one connection and
  `ExtractResult.moment()` says why.
- `ExtractPlanner.estimate` asks the dialect's `tableStatisticsGenerator()` for rows and bytes; `ExtractPlanner.plan`
  spreads the parts of all connections over the sources by size; a small table gets one part, and no part is smaller
  than `minPartBytes`.
- `ParallelExtract` cuts a table: by the dialect's `readSplitGenerator()` ranges (`Split.RANGES`), else by ranges of
  the key column (`Split.KEY`), else whole (`Split.WHOLE`). Every part is one statement on one connection.
- `ColumnReader` reads each column with the getter of its `ColumnKind` into a `ColumnBatch`; the batch goes to the
  `BatchSink` that `ExtractTarget.open(source, part, columns)` made for that part, on the thread that reads it.
- The target hears `prepare`, `open` per part, `end` or `abort` per part, then `complete` (or `abort`) and `close`.
  `ExtractResult` holds the plan, the moment, and per source the split, parts, rows, longest part, files and failure.

## Read on

- `src/test/java/org/eclipse/daanse/sql/jdbc/extract/common/ParallelExtractOracleTest.java`: the owner, a reader
  with `SELECT` only, the same reader with `FLASHBACK`, and a statement among the sources; each read on its moment.
- `src/test/java/org/eclipse/daanse/sql/jdbc/extract/common/ParallelExtractPostgreSqlTest.java`: tables cut by page
  ranges on one moment while a writer changes them; objects without pages read whole or by key.
- `src/test/java/org/eclipse/daanse/sql/jdbc/extract/common/ParallelExtractFailurePostgreSqlTest.java`: how a run
  ends when a statement fails, runs too long, or the run is closed, interrupted or loses a connection.
- `src/test/java/org/eclipse/daanse/sql/jdbc/extract/common/ParallelExtractDuckDbTest.java`: a table without
  storage ranges cut by its key; a failing sink is aborted once and the next source is still read.
- `src/test/java/org/eclipse/daanse/sql/jdbc/extract/common/ExtractDuckDbTest.java`: the schedules and the order
  of the result.
- `src/test/java/org/eclipse/daanse/sql/jdbc/extract/common/ExtractPlannerTest.java` and `ExtractProfileTest.java`:
  the parts per source and the measured rule of the profile.
- `src/test/java/org/eclipse/daanse/sql/jdbc/extract/common/NamesNoDatabaseTest.java`: keeps this module free of
  database names.

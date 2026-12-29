# Daanse SQL JDBC Extract

Reads tables and statements of a database on one moment, cut into parallel parts, into a target: Parquet files, CSV
files, or your own. This page is the entry to the modules; each has its own page.

## Example

```java
Dialect dialect = DialectFactories.forProductName("PostgreSQL").orElseThrow().createDialect(dataSource);

ExtractResult result = Extract.from(dataSource, dialect)
        .table(new TableReference(Optional.of(new SchemaReference("shop")), "sales"))
        .table(TableRead.of(orders).columns("id", "amount").filter("amount > 0").keyColumn("id"))
        .statement("per_store", "SELECT store, sum(amount) FROM shop.sales GROUP BY store")
        .profile(ExtractProfile.load(Path.of("extract-profile.properties")))
        .into(ParquetTarget.at(dir).codec("zstd").memoryLimit("8GB").onFile(file -> upload(file.path())))
        .run();
System.out.print(result.report());
```

## Modules

| Module | What it holds |
| --- | --- |
| [`common`](common/README.md) | `Extract`, `ExtractProfile`, `TableRead`, `StatementRead`, `ExtractTarget` |
| [`into/common`](into/common/README.md) | `RollingFiles`, `FileSizing`: what every file target shares |
| [`into/arrow`](into/arrow/README.md) | `ArrowColumns`: a column batch as Arrow vectors |
| [`into/parquet`](into/parquet/README.md) | `ParquetTarget`, `DuckDbLoad` |
| [`into/csv`](into/csv/README.md) | `CsvTarget`, `CsvFormat`, `CsvValues`, `ColumnFormatter` |
| [`bench`](bench/README.md) | `ExtractBench`: finds the fastest settings for a list of tables |

The moment comes from [`jdbc/consistent`](../consistent/README.md), the dialect from `dialect/api` and
`dialect/db/*`. Nothing in `common` names a database; a test keeps it so.

## How it works

- A source is a `TableRead` (a table as the database stores its name, optionally columns, a filter over alias `t` and a
  whole-number key column) or a `StatementRead` (any statement, read whole on one connection). The extract writes the
  table statements itself, every name quoted by the dialect.
- A table is cut by the storage ranges of its database where it has them (PostgreSQL from 14 by `ctid` pages, Oracle by
  `ROWID` ranges); without them, or for a view or a partitioned parent, by key ranges where it names a key column;
  otherwise it is read whole.
- On Oracle every table statement names the moment (`AS OF SCN`). A table that refuses it, or a statement among the
  sources, sends the whole read to one connection in a read-only transaction: still one moment, no parallel parts;
  `ExtractResult.moment()` and the report say why.
- A target opens one `BatchSink` per part, on the thread that reads the part, sees column names and kinds (never a
  JDBC type), and gets `end()` or `abort(cause)` for every part.
- Every file target writes a file under a temporary name and renames it when complete, so whoever watches the folder
  never sees half a file.

## The profile: every setting, with its measured default

`ExtractProfile.recommended(clientCores, serverCores, maxConnections)` gives the measured rule;
`ExtractProfile.builder()` starts from it for the cores of this machine; the [bench](bench/README.md) gives a profile
measured against your system (`extract-profile.properties`, read by `ExtractProfile.load`).

- `connections`: 1.5 times the server's cores, at most 3 times the client's cores and `maxConnections`. Measured: 42
  for 28 against 28 cores, 64 for 30 against 42, 48 for 16 against 42.
- `partsPerConnection`: 2. One to four made no difference; more than one evens out a slow last part.
- `fetchSize`: 50 000 below 16 connections, 10 000 up to 32, 2 000 above; many connections with large fetches wait on
  each other.
- `schedule`: `LARGEST_FIRST`, best on both databases measured; `SEQUENTIAL` reads one source after the other.
- `virtualThreads`: on where the connections exceed 1.5 times the client's cores; a fifth more with 48 connections on
  16 client cores, no gain where the client has the cores.
- `queryTimeout`: none; set it for unattended runs.
- `minPartBytes`: 16 MB; a smaller table is read whole.

## Rights

| Database | Needed | Optional |
| --- | --- | --- |
| PostgreSQL | `SELECT` on the tables | none |
| Oracle | `SELECT` on the tables | `FLASHBACK` on another owner's table, granted by that owner: parallel parts |
| DuckDB | none | none |

No grant of `SYS` or a DBA is needed anywhere; sizes come from the statistics a reading user sees. Per database:
[PostgreSQL](../../dialect/db/postgresql/README.md), [Oracle](../../dialect/db/oracle/README.md),
[DuckDB](../../dialect/db/duckdb/README.md).

## Read on

- `common/src/test/java/org/eclipse/daanse/sql/jdbc/extract/common/ParallelExtractOracleTest.java`: the whole read
  with the rights of an owner, a reader with `SELECT` only and a reader with `FLASHBACK`.
- `into/parquet/src/test/java/org/eclipse/daanse/sql/jdbc/extract/into/parquet/ExtractPostgreSqlTest.java`: two tables
  on one moment into Parquet and on into DuckDB.

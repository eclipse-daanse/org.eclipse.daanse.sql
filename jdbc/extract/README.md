# Daanse SQL JDBC Extract

Reads tables and statements of a database **on one moment**, cut into **parallel parts**,
into a **target**: Parquet files, CSV files, or your own.

```java
ExtractResult result = Extract.from(dataSource, dialect)
        .table(new TableReference(Optional.of(new SchemaReference("shop")), "sales"))
        .table(TableRead.of(orders).columns("id", "amount").filter("amount > 0").keyColumn("id"))
        .statement("per_store", "SELECT store, sum(amount) FROM sales GROUP BY store")
        .profile(ExtractProfile.load(Path.of("extract-profile.properties")))
        .into(ParquetTarget.at(dir).codec("zstd").memoryLimit("8GB").onFile(file -> upload(file)))
        .run();
System.out.print(result.report());
```

## Modules

| Module | What it holds | Needs |
| --- | --- | --- |
| `common` | `Extract`, `ExtractProfile`, `TableRead`, `StatementRead`, `ExtractTarget`, `ColumnBatch`, `ParallelExtract`, `ExtractPlanner` | `jdbc.consistent`, the dialect API |
| `into/common` | `RollingFiles`, `FileSizing`: what every file target shares | `common` |
| `into/arrow` | `ArrowColumns`: a column batch as Arrow vectors | Arrow |
| `into/parquet` | `ParquetTarget`, `DuckDbLoad` | Arrow, DuckDB |
| `into/csv` | `CsvTarget`, `CsvFormat`, `CsvValues`, `ColumnFormatter` | FastCSV |
| `bench` | `ExtractBench`: finds the fastest settings for a list of tables | a tool, exports nothing |

Nothing in `common` names a database; a test keeps it so. What differs per database is
behind the dialect: the moment, the storage ranges, the statistics and the quoting.

## Sources

- A `TableRead` names a table as the database stores it, optionally columns, a filter (a
  condition over that table, alias `t`) and a whole-number key column. The extract writes
  the statements itself, every name quoted by the dialect.
- A `StatementRead` is any statement, read whole on one connection.

A table is cut by the **storage ranges** of its database where it has them: PostgreSQL
from 14 by `ctid` page ranges (plain and materialized tables only), Oracle by `ROWID`
ranges from a sample of blocks or rows. Without them, or for a view or a partitioned
parent, a table that names a key column is cut into key ranges; otherwise it is read whole.

On Oracle every table statement names the moment (`AS OF SCN`). A table that refuses it (no
FLASHBACK grant of its owner, a definition younger than the moment) or a statement among
the sources sends the whole read to one connection in a read-only transaction: still one
moment, but no parallel parts; `ExtractResult.moment()` and the report say why. Measured
on Oracle 11, 18, 21 and 23 (`-Doracle.images=...` runs `ParallelExtractOracleTest` on
more than the default 23).

## The profile: every setting, with its measured default

`ExtractProfile.recommended(clientCores, serverCores, maxConnections)` gives the measured
rule; `ExtractProfile.builder()` starts from it for the cores of this machine; a bench
gives a profile measured against your system (`extract-profile.properties`).

| Setting | Default | Measured |
| --- | --- | --- |
| `connections` | 1.5 × the server's cores, at most 3 × the client's cores and `maxConnections` | measured 42 for 28 against 28 cores, 64 for 30 against 42, 48 for 16 against 42 |
| `partsPerConnection` | 2 | 1 to 4 made no difference; more than 1 evens out a slow last part |
| `fetchSize` | 50 000 below 16 connections, 10 000 up to 32, 2 000 above | many connections with large fetches wait on each other |
| `schedule` | `LARGEST_FIRST` | best on both databases measured; `SEQUENTIAL` reads one source after the other, each with all connections |
| `virtualThreads` | on where the connections exceed 1.5 × the client's cores | a fifth more with 48 connections on 16 client cores; no gain where the client has the cores |
| `queryTimeout` | none | set it for unattended runs |
| `minPartBytes` | 16 MB | a smaller table is read whole |

## Targets

- **Parquet** (`ParquetTarget`): rolling files per part; an embedded DuckDB writes them
  from Arrow batches. Codec, rows per file or file size, row group rows, writer threads,
  memory limit and spill folder are settings. `DuckDbLoad.replace(...)` loads the files
  into a DuckDB table.
- **CSV** (`CsvTarget`): FastCSV; every character of the file (`CsvFormat`), the text of
  every kind of value (`CsvValues`) and a function per column (`ColumnFormatter`); gzip on
  request. Plain records and functions, so a transformation outside this repository can
  fill them.
- **Your own**: implement `ExtractTarget`. It opens one `BatchSink` per part, on the thread
  that reads the part, sees column names and kinds (never a JDBC type), and gets `end()` or
  `abort(cause)` for every part.

Every file target writes a file under a temporary name and renames it when it is
complete, so whoever watches the folder never sees half a file; a part that fails deletes
the file it was writing.

## Rights

| Database | Needed | Optional |
| --- | --- | --- |
| PostgreSQL | `SELECT` on the tables | — |
| Oracle | `SELECT` on the tables | `FLASHBACK` on another owner's table, granted by that owner: its parts are read in parallel instead of on one connection |
| DuckDB | — | — |

No grant of `SYS` or a DBA is needed anywhere; sizes come from the statistics a reading
user sees (`ALL_TABLES`, and `USER_SEGMENTS` for its own tables).

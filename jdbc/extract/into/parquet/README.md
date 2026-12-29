# Daanse SQL JDBC Extract Into Parquet

Writes the rows of an extract into Parquet files: one folder per source, rolling files per part, each handed on as
soon as it is complete. An embedded DuckDB writes the files from Arrow batches.

## Example

```java
ExtractResult result = Extract.from(dataSource, dialect)
        .table(new TableReference(Optional.of(new SchemaReference("shop")), "sales"))
        .profile(ExtractProfile.load(Path.of("extract-profile.properties")))
        .into(ParquetTarget.at(dir).codec("zstd").memoryLimit("8GB").onFile(file -> upload(file.path())))
        .run();

try (Connection duck = DriverManager.getConnection("jdbc:duckdb:")) {
    long rows = DuckDbLoad.replace(duck, "sales", result.source("sales").files());
}
```

## How it works

- `ParquetTarget.at(dir)` sets codec (`zstd` by default), rows per file or a `FileSizing` (256 MB files), row group
  rows, writer threads, memory limit, spill folder and the `onFile` listener.
- `prepare` takes the estimates of the planner and fixes, per source, the rows per file and the rows of a row group
  (about 128 MB of rows, between 100 000 and 1 000 000). DuckDB writes with one thread per two connections of the
  client's cores unless `threads` says otherwise.
- `open` returns the sink of one part (`ParquetFiles`, over `into/common`'s `RollingFiles`); each batch becomes Arrow
  vectors (`into/arrow`) and goes through a queue into one `COPY ... TO ... (FORMAT parquet)` per file.
- A file is complete under its final name when its COPY has ended; a failing part ends its COPY, gives back its Arrow
  memory and deletes its unfinished file.
- `files(source)` lists the complete files; `DuckDbLoad.replace(connection, table, files)` loads them into a DuckDB
  table, which reads Parquet in parallel.

## Read on

- `src/test/java/org/eclipse/daanse/sql/jdbc/extract/into/parquet/ExtractPostgreSqlTest.java`: two tables of PostgreSQL
  on one moment, planned by size, into Parquet and on into DuckDB, though the source changes meanwhile.
- `src/test/java/org/eclipse/daanse/sql/jdbc/extract/into/parquet/TypeTableDuckDbTest.java`,
  `TypeTablePostgreSqlTest.java` and `TypeTableOracleTest.java`: one column per type of the database, each checked for
  the type DuckDB sees in the file and for its value (`TypeTable` holds the shared check).
- `src/test/java/org/eclipse/daanse/sql/jdbc/extract/into/parquet/ParquetFilesFailureTest.java`: a part that fails in
  its second file leaves the first, deletes the second, and no thread or memory outlives it.
- `src/test/java/org/eclipse/daanse/sql/jdbc/extract/into/parquet/ParquetFilesPostgreSqlTest.java`: a table read in
  page ranges on one moment lands in rolling files that together hold every row once.

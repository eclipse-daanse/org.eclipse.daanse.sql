# Daanse SQL JDBC Extract Into Arrow

Turns the columns and batches of an extract into Apache Arrow: the schema of a part and the vectors that hold its
rows. It is the bridge between the extract's own `ColumnBatch` and a target that wants Arrow, such as the Parquet
target, which streams Arrow batches into an embedded DuckDB.

## Example

```java
ArrowColumns arrow = ArrowColumns.of(columns);                 // the Columns of one part
Schema schema = arrow.schema();

try (VectorSchemaRoot root = VectorSchemaRoot.create(schema, allocator)) {
    arrow.fill(root, batch);                                   // a ColumnBatch into the vectors
}
```

## How it works

- `ArrowColumns.of(Columns)` picks one Arrow type per `ColumnKind` and builds one `Setter` per column.
- `schema()` is the Arrow `Schema` of the part.
- `fill(VectorSchemaRoot, ColumnBatch)` writes the rows of a batch into the vectors: primitive kinds without boxing,
  a decimal without a declared precision as text that keeps every digit, a point in time in UTC.
- Nothing here reads a database or writes a file; `into/parquet` holds the allocator and the stream.

## Read on

- `src/main/java/org/eclipse/daanse/sql/jdbc/extract/into/arrow/ArrowColumns.java`: the type of each kind and the
  setters.
- `jdbc/extract/into/parquet/src/test/java/org/eclipse/daanse/sql/jdbc/extract/into/parquet/TypeTableDuckDbTest.java`:
  every DuckDB type through the Arrow vectors and back; types without a kind of their own become text.

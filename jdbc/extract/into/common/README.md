# Daanse SQL JDBC Extract Into Common

What every file target of an extract shares: files that roll by rows, appear under their final name only when
complete, and a size rule for how many rows a file holds. A format module (Parquet, CSV) only says how one file is
written.

## Example

```java
RollingFiles files = new RollingFiles(dir, "txt", file -> upload(file.path()));

BatchSink sink = files.sink("sales", 0, 1_000_000,
        path -> new RollingFiles.FileWriter() { /* write a batch, finish the file */ });

long rowsPerFile = FileSizing.defaults().rowsPerFile(estimate);   // about 256 MB of a file on disk
```

A target keeps one `RollingFiles` for the run and returns `files.sink(source, part, rowsPerFile, writers)` from
`ExtractTarget.open`.

## How it works

- `FileSizing(targetFileBytes, compression)` turns what the planner knows about a source (`ExtractPlanner.Estimate`)
  into `rowsPerFile`: the file should reach about `targetFileBytes`, where a row takes `compression` times its size in
  the database.
- `RollingFiles(dir, extension, complete)` makes one `BatchSink` per part through `sink(source, part, rowsPerFile,
  writers)`; the files of a source go to its own folder (`folder(source)`).
- `FileWriters` opens one `FileWriter` of the target's format per file; the sink hands it the batches and starts a
  new file when `rowsPerFile` is reached.
- A file is named `part-<part>-<index>.<extension>`. It is written under a temporary name (`.tmp` appended) and
  renamed when complete; then `Complete` hears of it as a
  `RollingFiles.File(source, part, index, path, rows)`, while the part reads on. A part that fails deletes the file
  it was writing; files it completed before stay.

## Read on

- `src/test/java/org/eclipse/daanse/sql/jdbc/extract/into/common/RollingFilesTest.java`: files roll by rows and are
  handed on under their own name; a failed part deletes only its unfinished file.
- `src/main/java/org/eclipse/daanse/sql/jdbc/extract/into/common/RollingFiles.java`: the flow of one part in full.

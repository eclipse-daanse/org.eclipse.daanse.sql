# Daanse SQL JDBC Extract Into CSV

Writes the rows of an extract into CSV files with FastCSV: one folder per source, rolling files per part, each handed
on as soon as it is complete, compressed with gzip on request. The characters of the file, the text of each kind of
value and a function per column are settings, so the files fit the reader that takes them.

## Example

```java
ExtractResult result = Extract.from(dataSource, dialect)
        .table(new TableReference(Optional.of(new SchemaReference("shop")), "sales"))
        .into(CsvTarget.at(dir)
                .format(f -> f.fieldSeparator(';').lineDelimiter(CsvFormat.LineDelimiter.CRLF).nullText("NULL"))
                .values(v -> v.date("dd.MM.yyyy").decimalSeparator(',').trueText("ja").falseText("nein"))
                .column("amount", (column, value) -> money.format(value))
                .fileRows(5_000_000).gzip(true))
        .run();
```

## How it works

- `CsvFormat` holds every character of the file: separator, quote, quote strategy (`REQUIRED`, `ALWAYS`, `NON_EMPTY`,
  `EMPTY`), line delimiter, header, comment character, null text, charset, byte order mark.
- `CsvValues` holds the text of each kind of value: date, time and timestamp patterns, zone, decimal and group
  separators, true and false text, binary as hex or Base64.
- `ColumnFormatter` is a function of a column and its value to text; `CsvTarget.column(name, formatter)` sets it for
  the column of that name in every source that has one.
- `CsvTarget.prepare` takes the estimates and fixes the rows per file (`targetFileBytes`, 256 MB by default, or
  `fileRows`; sized for text or for gzip). `open` picks one text function per column and returns the sink of one part
  over `into/common`'s `RollingFiles`.
- Files are `.csv` or `.csv.gz`, written under a temporary name and renamed when complete; `files(source)` lists them.
- `CsvFormat` and `CsvValues` are plain records and `ColumnFormatter` an interface, so a transformation outside this
  repository can build them.

## Read on

- `src/test/java/org/eclipse/daanse/sql/jdbc/extract/into/csv/CsvRoundTripPostgreSqlTest.java`: a table of PostgreSQL
  through CSV files into DuckDB: the same sums, every column of the kind it had.
- `src/test/java/org/eclipse/daanse/sql/jdbc/extract/into/csv/CsvTargetDuckDbTest.java`: every character and every
  value text set; the default files, compressed, read back with the same values.

# Daanse SQL JDBC Extract Bench

Finds the fastest way to read a list of tables against your database and writes it down as a fixed profile, so that
production runs do not measure. The bench reads your real tables, through `Extract`, exactly as a production read
does, with one setting changed at a time. It is a tool, not an API; it exports nothing.

## Example

For PostgreSQL, with the tables in a file:

```sh
export SHOP_PASSWORD='...'
java -cp 'bench/*:lib/*' org.eclipse.daanse.sql.jdbc.extract.bench.BenchMain \
    --url jdbc:postgresql://db:5432/shop --user reader --password-env SHOP_PASSWORD \
    --tables-file tables.txt --server-cores 16 --out bench-shop
```

```text
# tables.txt: one source per line, # starts a comment
shop.sales
shop.orders:id
per_store=SELECT store, count(*) FROM shop.sales GROUP BY store
```

For Oracle, names as the dictionary stores them (unquoted names in upper case), on the service of the database:

```sh
java -cp 'bench/*:lib/*' org.eclipse.daanse.sql.jdbc.extract.bench.BenchMain \
    --url jdbc:oracle:thin:@//db:1521/SHOPPDB --user reader --password-file ./reader.pw \
    --tables SHOP.SALES,SHOP.STORES --server-cores 8 --repeat 3 --max-minutes 90
```

The class path holds the bench, the extract and consistent-read jars, the dialect jar of your database
(`dialect.db.postgresql`, `dialect.db.oracle`, `dialect.db.duckdb`, ...) and its JDBC driver. The bench finds its
dialect at runtime (`DialectFactories.forConnection`); a database that no dialect jar supports runs with the ANSI
dialect.
`--sink parquet` also needs the Parquet target and DuckDB on the class path.

## How it works

- `BenchMain` reads the arguments, makes a data source over the URL, finds the dialect and starts an `ExtractBench`.
- `ExtractBench.estimate` asks the dialect for the size of each table; the size classes (large: at least a tenth of all
  bytes, small: below a hundredth) go into the log and the summary.
- One **variant** is a combination of connections, parts per connection, fetch size, thread kind (platform or
  virtual) and schedule. It becomes an `ExtractProfile` and one `Extract` reads every table with it. A bench reads a
  database without a fixed moment too (`allowInconsistent`).
- A variant is judged by the best of `--repeat` reads, by rows per second. Every read must give each table the rows of
  the first read; a read that gives other rows, or fails, marks the variant with the problem and it cannot win.
- The **staged mode** (default) starts from the first number of `--connections`, 2 parts per connection, fetch size
  10 000, platform threads and the `shared` schedule, then varies one setting at a time and keeps the best: connections,
  fetch size, parts per connection, thread kind, schedule; then connections at 0.75, 0.875, 1.125 and 1.25 times the
  best. The **full mode** (`--mode full`) measures every combination of the lists.
- Both modes end by measuring the two best variants once more, with one read more than `--repeat`; the better of the
  two wins. `BenchReport` then writes the files.
- `--max-minutes` bounds the run: no new variant starts after it (the log says `time limit reached, skipped`).

## Command line

Required: `--url`, and `--tables` or `--tables-file`. Every other option has a default; a list takes numbers or
names separated by commas.

- `--url <jdbc url>`: the database.
- `--user <name>`; `--password-env <VAR>` or `--password-file <file>`: the password comes from there, never printed.
- `--tables <a,b,c>`: sources on the command line. `--tables-file <file>`: one source per line, blank lines and lines
  starting with `#` skipped. If both are given, `--tables` is used. A statement that contains a comma needs the file.
  The line forms are `schema.table`, `schema.table:key` (a whole-number key column, for a database without storage
  ranges: the table is then cut by key) and `name=SELECT ...` (a statement, read whole). Without a schema the table is
  taken as the connection finds it.
- `--connections <n,...>`: default a quarter, half, once, one and a half and twice the client's cores, rounded and
  without duplicates. Widen it when the best sits at the end of the list.
- `--parts-per-connection <n,...>`: default `1,2,4`; the parts a table is cut into per connection. Change it only
  for very uneven tables.
- `--fetch <n,...>`: default `2000,10000,50000`; the rows per round trip. Large suits few connections, small many.
- `--threads <platform,virtual>`: default both. Virtual threads help where the client has fewer cores than
  connections; drop one kind to halve that stage.
- `--schedule <sequential,shared,interleaved,largest_first>`: default all four; how the tables share the
  connections. Drop it to the one you will use when the tables are few.
- `--repeat <n>`: default 2; reads per variant, the best counts. Raise it on a noisy system, lower it for a first look.
- `--mode <staged|full>`: default `staged`. `full` multiplies the lists: use it with short lists.
- `--sink <count|parquet>`: default `count`; `count` only counts the rows, `parquet` writes Parquet files (deleted
  after each read) so that the write side counts too. Use `parquet` when production writes files.
- `--max-minutes <n>`: default 360. Set it to what you can wait.
- `--server-cores <n>`: the cores of the database server; default not given. The summary then sets the measured best
  beside the recommendation for these cores.
- `--out <dir>`: default `./extract-bench-<yyyyMMdd-HHmm>`.

## What it writes

Into `--out`:

- `results.csv`: every measurement, with the columns `stage`, `connections`, `partsPerConnection`, `fetchSize`,
  `threads`, `schedule`, `millis`, `rowsPerSecond`, `rows`, `clientCores` (the client's CPU use during the read) and
  `problem`.
- `summary.md`: the database and its dialect, the moment, the client's cores and CPU limit, the server's cores, the
  recommendation beside the measured best, the mode; a table of the tables (class, rows and bytes from the statistics,
  rows read, how each was cut, parts, longest part); one section per stage with its variants; the best variant with
  its profile.
- `extract-profile.properties`: the best settings, with the keys `connections`, `partsPerConnection`, `fetchSize`,
  `batchSize`, `virtualThreads`, `schedule`, `queryTimeout`, `allowInconsistent`, `minPartBytes` and `note` (when,
  against what, how fast).

A production run reads the profile and runs without measuring:

```java
ExtractProfile profile = ExtractProfile.load(Path.of("bench-shop/extract-profile.properties"));
Extract.from(dataSource, dialect).table(sales).profile(profile).into(target).run();
```

The profile has `allowInconsistent=true`, because the bench also reads databases without a fixed moment; set it to
`false` (`profile.toBuilder().allowInconsistent(false).build()`) where production must refuse such a database.

## The guidance it starts from

`ExtractProfile.recommended(clientCores, serverCores, maxConnections)` is the measured rule and the point to compare
the result with:

- connections: about 1.5 times the server's cores, at most 3 times the client's cores;
- fetch size by connections: 50 000 below 16, 10 000 up to 32, 2 000 above;
- virtual threads where the connections exceed 1.5 times the client's cores, that is where the client is the limit;
- parts per connection 2, schedule `LARGEST_FIRST`.

Measurements compare only under the same client and server cores. The summary names the client's cores and its CPU
limit (a container's `cpu.max`) and, with `--server-cores`, the server's cores; do not carry a profile to a client or
server of another size without measuring again.

## Read on

- `src/main/java/org/eclipse/daanse/sql/jdbc/extract/bench/BenchMain.java`: the arguments and their defaults.
- `src/main/java/org/eclipse/daanse/sql/jdbc/extract/bench/ExtractBench.java`: `Settings`, the staged and the full
  mode, the judging of a variant.
- `src/main/java/org/eclipse/daanse/sql/jdbc/extract/bench/BenchReport.java`: the three files.
- `src/test/java/org/eclipse/daanse/sql/jdbc/extract/bench/ExtractBenchDuckDbTest.java`: every stage runs and the best
  becomes a profile; the line forms of a table, with key, and of a statement.
- `src/test/java/org/eclipse/daanse/sql/jdbc/extract/bench/ExtractBenchContainerTest.java`: the bench against
  PostgreSQL or Oracle in a container, tables of given sizes (`-Dbench.db`, `bench.tables`, `bench.connections`,
  `bench.cpus`, `bench.out`).
- `src/test/java/org/eclipse/daanse/sql/jdbc/extract/bench/ImportsNoDialectTest.java`: the bench names no dialect
  module; the jar on the class path decides.

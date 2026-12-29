# Daanse SQL JDBC Extract Bench

Finds the fastest way to read a list of tables against **your** database, and writes it
down as a fixed profile for production runs, which then no longer measure.

```sh
java -cp '<the bench jar, the extract and dialect jars, the JDBC driver>' \
    org.eclipse.daanse.sql.jdbc.extract.bench.BenchMain \
    --url jdbc:postgresql://db:5432/shop --user reader --password-env SHOP_PASSWORD \
    --tables-file tables.txt
```

```text
# tables.txt: one per line
shop.sales
shop.orders:id
per_store=SELECT store, count(*) FROM shop.sales GROUP BY store
```

- Tables are written as the database stores their names (Oracle keeps unquoted names in
  upper case); `schema.table:key` names a key column for a database without storage
  ranges; `name=SELECT ...` is a statement, read whole. `--tables a,b,c` takes tables on
  the command line; a statement with a comma needs the file.
- The password comes from an environment variable or a file and is never printed.
- `--server-cores <n>` names the cores of the database server: the summary then sets the measured best beside the
  recommendation for these cores. Compare measurements only under the same client and server cores; the summary
  names the client's CPU limit.
- Every read goes through `Extract`, exactly as a production read does.
- The dialect is found at runtime (`Dialects.forConnection`): the jar of a dialect module on
  the class path is enough; a database none of them supports runs with the ANSI dialect.

## What it measures

The staged mode varies one setting at a time and keeps the best: connections, fetch size,
parts per connection, thread kind, schedule; then more connections around the best number.
The full mode measures every combination (`--mode full`). Both end by measuring the two
best variants once more. Every read must give each table the rows of the first read; a
variant that does not is marked.

Without arguments the connections go from a quarter to twice the client's cores, the fetch
sizes are 2 000, 10 000 and 50 000, parts per connection 1, 2 and 4, both thread kinds and
every schedule. `--sink parquet` writes Parquet files (deleted after each read) instead of
only counting the rows; `--max-minutes` bounds the run.

## What it writes

Into `--out` (default `extract-bench-<time>`):

- `results.csv`: every measurement;
- `summary.md`: the database, the tables with their size class from the statistics
  (large: at least a tenth of all bytes, small: below a hundredth), how each table was cut
  and read with the best settings, every stage, the best variant;
- `extract-profile.properties`: the best settings, for `ExtractProfile.load(...)`.

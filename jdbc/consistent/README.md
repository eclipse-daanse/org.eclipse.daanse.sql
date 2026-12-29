# Daanse SQL JDBC Consistent Read

`ConsistentRead` lets several reads see a database as of one moment, on several connections at once where the
database allows it. It writes nothing: every transaction ends with a rollback. It names no database: how a moment is
held comes from the dialect's `ConsistentReadGenerator`.

## Example

```java
Dialect dialect = DialectFactories.forProductName("PostgreSQL").orElseThrow().createDialect(dataSource);

try (ConsistentRead read = ConsistentRead.open(dataSource, dialect.consistentReadGenerator(),
        ConsistentRead.Options.parallel(16).withQueryTimeout(Duration.ofHours(2)))) {
    List<Outcome<Long>> counts = read.run(List.of(
            new Read<>("sales", c -> count(read, c, "sales")),
            new Read<>("stores", c -> count(read, c, "stores"))));
}
```

`count` makes its statement with `read.statement(connection)` over `read.tableAt("sales")`, so that a database that
names the moment in every statement gets it.

## How it works

- `open` takes the first connection, runs the generator's `begin()` and `momentQuery()` and keeps the transaction.
- By the generator's `sharing()`: `CONNECTIONS` opens further connections and runs `join(moment)` on each;
  `STATEMENTS` opens them too, and every table statement names the moment (`tableAt`); `ONE_CONNECTION` keeps one
  connection and the reads take turns; `NONE` is refused unless `Options.allowingInconsistent()`.
- `run` takes the reads in order and gives each to a free connection (platform threads, or virtual threads with
  `onVirtualThreads()`); the result is one `Outcome` per read, with its value or its failure and its time.
- Where a source cannot name the moment, `toOneConnection()` closes the other connections and every read runs on the
  first, whose read-only transaction has held one moment since `open`. `ParallelExtract.placeOnTheMoment` does this on
  its own.
- `close` cancels running statements, waits for the reads, and rolls back.

## How each database holds the moment

| Database | Moment | Parallel connections |
| --- | --- | --- |
| PostgreSQL (9.2 on) | a repeatable-read, read-only transaction exports its snapshot; the others import it | yes |
| Oracle | every table statement names one change number (`AS OF SCN`) | yes, for tables; else one connection |
| DuckDB | one transaction | no: the reads take turns on one connection |
| others | none | only with `allowingInconsistent()`, each connection as of its own start |

Every one works with the rights of a plain reading user. On Oracle a user reads its own tables as of the change number
without any grant, another owner's table with that owner's `GRANT FLASHBACK ON <table>`. `toOneConnection` is the
answer to:

- a table without the FLASHBACK grant (`ORA-41900`; `ORA-01031` before 23);
- a table created or changed in its definition after the change number (`ORA-01466`): Oracle maps time to change
  numbers in steps of seconds, so the number lies a few seconds behind the newest change;
- a statement that is not a read of one table.

Measured on Oracle 11, 18, 21 (XE) and 23 (Free) with a user that holds only `CREATE SESSION` and the grants of the
tables' owner.

## When a read fails, and ending a run

- A read that fails in the database (an `SQLException`) leaves its transaction unusable on most databases. A joined
  connection rolls back and joins the moment again. Where the first connection cannot join again because its
  transaction is the moment (PostgreSQL, and Oracle after `toOneConnection`), each of its reads runs under a
  savepoint, so a failure ends only that read and the moment stays for everyone.
- A read that fails in its own code (a full disk in a sink) keeps its connection. Reads no connection can take any
  more are reported as failed; the others go on.
- Make statements with `read.statement(connection)`, not `connection.createStatement()`: an interrupt of the thread
  in `run` cancels every running statement and throws `InterruptedException`; `close()` from another thread cancels
  them too; `Options.withQueryTimeout(...)` ends a statement that runs too long. A cancel reaches only a statement the
  server is running; a reader that is slow between two fetches notices the end through the interrupt, as
  `ParallelExtract` does after each batch.
- `Options.parallel(n)`, then one change at a time: `allowingInconsistent()`, `onVirtualThreads()`,
  `withQueryTimeout(...)`. Virtual threads were measured to help only beyond the best number of connections; below
  it they cost throughput.

## Read on

- `src/test/java/org/eclipse/daanse/sql/jdbc/consistent/ConsistentReadPostgreSqlTest.java`: reads on several
  connections all see the moment the read opened; a joined connection whose read failed joins again; the first one
  keeps the moment after a failed read.
- `src/test/java/org/eclipse/daanse/sql/jdbc/consistent/ConsistentReadDuckDbTest.java`:
  `statementsNameTheMomentUntilTheReadChangesToOneConnection` shows `tableAt` and `toOneConnection`;
  `aDatabaseWithoutAFixedMomentIsRefusedUnlessAskedFor` shows `NONE`.
- `jdbc/extract/common/src/test/java/org/eclipse/daanse/sql/jdbc/extract/common/ParallelExtractOracleTest.java`:
  the Oracle cases above with real users and grants.

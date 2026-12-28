# Daanse SQL JDBC Consistent Read

`ConsistentRead` lets several reads see a database **as of one moment**, on several
connections at once where the database allows it. It writes nothing: every transaction
ends with a rollback.

```java
try (ConsistentRead read = ConsistentRead.open(dataSource, dialect.consistentReadGenerator(),
        ConsistentRead.Options.parallel(16).withQueryTimeout(Duration.ofHours(2)))) {
    List<Outcome<Long>> counts = read.run(List.of(
            new Read<>("sales", c -> count(read, c, "sales")),
            new Read<>("stores", c -> count(read, c, "stores"))));
}
```

## How each database holds the moment

The dialect says how (`ConsistentReadGenerator`); this module names no database.

| Database | Moment | Parallel connections |
| --- | --- | --- |
| PostgreSQL (9.2 on) | a repeatable-read, read-only transaction exports its snapshot; the others import it | yes |
| Oracle | every table statement names one change number (`AS OF SCN`), read with `TIMESTAMP_TO_SCN(SYSTIMESTAMP)` | yes, for tables; otherwise one read-only transaction |
| DuckDB | one transaction | no: the reads take turns on one connection |
| others | none | only with `allowingInconsistent()`, each connection as of its own start |

Everything here works with the rights of a plain reading user; nothing needs a grant of
`SYS` or a DBA.

On Oracle the moment lives in the statements (`Sharing.STATEMENTS`): a read puts a table on
it with `read.tableAt(table)`. A user reads its own tables as of the change number without
any grant, another owner's table with that owner's `GRANT FLASHBACK ON <table>`. Where a
source cannot name the moment, `read.toOneConnection()` closes the other connections and
every read runs on the first one, whose read-only transaction has held one moment since
`open`; `ParallelExtract.placeOnTheMoment` does this on its own:

- a table without the FLASHBACK grant (`ORA-41900`; `ORA-01031` before 23);
- a table created or changed in its definition after the change number (`ORA-01466`):
  Oracle maps time to change numbers in steps of seconds, so the number lies a few seconds
  behind the newest change;
- a statement that is not a read of one table.

Measured on Oracle 11, 18, 21 (XE) and 23 (Free) with a user that holds only `CREATE
SESSION` and the grants of the tables' owner.

## When a read fails

- A read that fails **in the database** (an `SQLException`) leaves its transaction
  unusable on most databases. A joined connection rolls back and joins the moment again.
  Where the first connection cannot join again because its transaction *is* the moment
  (PostgreSQL, and Oracle for `toOneConnection`), each of its reads runs under a savepoint,
  so a failure ends only that read and the moment stays for everyone.
- A read that fails **in its own code** (a full disk in a sink) keeps its connection.
- Reads no connection can take any more are reported as failed; the others go on.

## Ending a run from outside

Make statements with `read.statement(connection)`, not `connection.createStatement()`:

- an interrupt of the thread in `run` cancels every running statement and throws
  `InterruptedException`;
- `close()` from another thread cancels the running statements, waits for the reads to
  give up their connections, then rolls back;
- `Options.withQueryTimeout(...)` ends a statement that runs too long.

A cancel reaches only a statement the server is running. A reader that is slow between two
fetches notices the end through the interrupt, as `ParallelExtract` does after each batch.

## Options

`Options.parallel(n)` and then one change at a time: `allowingInconsistent()`,
`onVirtualThreads()`, `withQueryTimeout(...)`. Virtual threads were measured to help only
beyond the best number of connections; below it they cost throughput.

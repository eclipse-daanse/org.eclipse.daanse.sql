# Daanse SQL JDBC Metadata

The metadata providers of the databases: each reads what plain JDBC metadata does not give (partial and descending
indexes, check constraints, sequences, synonyms, partitions, materialized views, comments) from the catalog of its
database. `MetadataProviders` finds the provider of a connection at runtime, without OSGi, so that code such as a
snapshot reader needs only the jar on the class path.

## Example

```java
try (Connection connection = dataSource.getConnection()) {
    MetadataProvider provider = MetadataProviders.forConnection(connection).orElse(MetadataProvider.EMPTY);
    List<Sequence> sequences = provider.getAllSequences(connection, null, "sales");
    Optional<List<IndexInfo>> indexes = provider.getAllIndexInfo(connection, null, "sales");
}
```

`MetadataProviders.forProduct(name, version)` does the same from the product name and version a snapshot holds.
Without a provider the result is empty, and the caller falls back to `DatabaseMetaData`.

## How it works

- `MetadataProviders.forConnection` reads `getDatabaseProductName()` and `getDatabaseProductVersion()` of the
  connection and calls `forProduct`.
- `forProduct` asks every `MetadataProviderFactory` that `ServiceLoader` finds (the list is in
  `META-INF/services/org.eclipse.daanse.sql.jdbc.api.MetadataProviderFactory`) whether it `supports(name, version)`;
  the matching factory makes the provider. The rules exclude each other, so the class path order never decides; should
  two match, the factory class name does.
- Each database has a factory and a provider; the table below says when a factory supports a product.
- A MariaDB server reached through MySQL's driver reports the product name `MySQL`; only its version names MariaDB.
  The lookup gives it the MariaDB provider, not the MySQL one.
- A provider answers what its database can: `Optional.empty()` or an empty list means "ask JDBC".

The factories' rules:

| Database | The factory supports when |
| --- | --- |
| DuckDB | the name contains `duckdb` |
| H2 | the name contains `h2` |
| MariaDB | the name contains `mariadb`, or the name contains `mysql` and the version contains `mariadb` |
| Microsoft SQL Server | the name contains `microsoft sql server` |
| MySQL | the name contains `mysql`, and neither name nor version names MariaDB |
| Oracle | the name contains `oracle` |
| PostgreSQL | the name contains `postgresql` |

## The contract test

`MetadataProviderContract` is one abstract test that every database runs against the same objects (tables with keys,
checks, indexes, comments, views, sequences, routines); each `*MetadataContractTest` subclass opens its database and
returns its provider. The container-based ones run with `-Dintegration.docker=true`.

## Read on

- `src/test/java/org/eclipse/daanse/sql/jdbc/metadata/MetadataProvidersTest.java`: every factory is found; each
  product gets its provider or none; at most one factory serves a product, in any order.
- `src/test/java/org/eclipse/daanse/sql/jdbc/metadata/MetadataProviderContract.java`: what every provider reports.
- `src/test/java/org/eclipse/daanse/sql/jdbc/metadata/MariaDbThroughTheMySqlDriverContractTest.java`: the MariaDB
  contract again, through MySQL's driver and the lookup.
- `src/test/java/org/eclipse/daanse/sql/jdbc/metadata/PostgreSqlMetadataContractTest.java`: a database's subclass of
  the contract.

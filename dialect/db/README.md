# Daanse SQL Database Modules

Each database has one module, `org.eclipse.daanse.sql.dialect.db.<x>`. Its dialect, in the package
`…db.<x>`, writes the SQL of the database. Its `MetadataProvider`, in the package
`…db.<x>.metadata`, reads what the JDBC driver does not report, or reports incompletely: keys,
constraints, indexes, triggers, sequences, synonyms, partitions, routines with their parameters and
bodies, comments, users and roles, memberships and grants. `MetadataProviders` (`jdbc/api`) picks
the provider for a connection or a database product name; `DatabaseServiceImpl` (`jdbc/impl`) reads
a whole snapshot with it. The helpers all providers share are in `…db.common.metadata`.

| Product | Module | Provider |
| --- | --- | --- |
| Oracle | `org.eclipse.daanse.sql.dialect.db.oracle` | `OracleMetadataProvider` |
| PostgreSQL | `org.eclipse.daanse.sql.dialect.db.postgresql` | `PostgreSqlMetadataProvider` |
| Microsoft SQL Server | `org.eclipse.daanse.sql.dialect.db.mssqlserver` | `MicrosoftSqlServerMetadataProvider` |
| MySQL | `org.eclipse.daanse.sql.dialect.db.mysql` | `MySqlMetadataProvider` |
| MariaDB | `org.eclipse.daanse.sql.dialect.db.mariadb` | `MariaDbMetadataProvider` |
| H2 | `org.eclipse.daanse.sql.dialect.db.h2` | `H2MetadataProvider` |
| DuckDB | `org.eclipse.daanse.sql.dialect.db.duckdb` | `DuckDbMetadataProvider` |

ClickHouse, Derby, Hive, Impala and SQLite have a dialect and no provider; their snapshot is what
the JDBC driver reports, in scope `USER`.

## Finding the dialect and the provider of a database

An application names the modules of the databases it works with, and nothing else: a database
whose module is not on the class path has no dialect and no provider. Each module names its
`DialectFactory` and its `MetadataProviderFactory` in `META-INF/services`. Outside OSGi,
`DialectFactories` (`dialect/api`) and `MetadataProviders` (`jdbc/api`) find them by the product
name the JDBC driver reports, with `java.util.ServiceLoader`:

```java
Optional<MetadataProvider> provider = MetadataProviders.forConnection(connection, MetadataScope.USER);
Optional<DialectFactory> factory = DialectFactories.forConnection(connection);
Dialect dialect = factory.orElseThrow().createDialect(connection);
```

Both answer empty for a database without its module. Without a provider, `DatabaseServiceImpl`
reads the snapshot through JDBC alone, in scope `USER`. In OSGi both factories are services of the module's bundle;
a dialect factory carries the property `org.eclipse.daanse.dialect.name`.

## Two scopes: the whole database, or what the user may see

A snapshot is read in one of two scopes, `MetadataScope`:

- **`DATABASE`** — the whole database: every schema with all its tables, views, keys, constraints,
  indexes, triggers, functions and procedures; every user and role, every membership, every grant.
- **`USER`** — the database as the connected user sees it: the schemas and objects it holds a right
  on, also in schemas of others; the roles it holds, its memberships, the grants that concern it.
  What it may not see is missing, without an error.

The scope is a property of the provider. One call with one parameter reads a database in a scope;
both scopes are two calls and two snapshots.

```java
MetadataProvider provider = MetadataProviders.forConnection(connection, MetadataScope.USER).orElseThrow();
MetaInfo info = new DatabaseServiceImpl().createMetaInfo(connection, provider, /* strict */ false);
info.structureInfo().requestedScope();   // USER
info.structureInfo().scope();            // USER
```

`MetadataProviders.forConnection(connection)` and `forProductName(name)` without a scope, and every
provider made with its constructor without arguments, read in `DATABASE`. A snapshot read without a
provider, `createMetaInfo(connection)` or with `MetadataProvider.EMPTY`, shows what the JDBC driver
shows the connected user, and says `USER` for both scopes: nothing else was asked for. `DATABASE`
needs the provider of the database.

### A connection that may not read the whole database

Reading in `DATABASE` needs a right on most databases. A connection that lacks it and asks for
`DATABASE` gets the whole snapshot in `USER`, never a mix of both, and the snapshot says so:

```java
MetaInfo info = new DatabaseServiceImpl().createMetaInfo(connection,
        MetadataProviders.forConnection(connection).orElseThrow());
info.structureInfo().requestedScope();   // DATABASE
info.structureInfo().scope();            // USER, where the connection lacks the right
```

Asked to be strict, the snapshot is not read at all; a `MetadataScopeException` names the product,
both scopes and the right that is missing:

```java
try {
    new DatabaseServiceImpl().createMetaInfo(connection, provider, /* strict */ true);
} catch (MetadataScopeException e) {
    e.product();       // "Oracle"
    e.requested();     // DATABASE
    e.available();     // USER
    e.requirement();   // "SELECT_CATALOG_ROLE or SELECT ANY DICTIONARY"
}
```

`MetadataProvider.effectiveScope(connection)` tells the scope a connection may read in, once per
snapshot; `scopeRequirement()` names the right `DATABASE` needs.

## Each database

| Database | `DATABASE` reads | `USER` reads | `DATABASE` needs |
| --- | --- | --- | --- |
| Oracle | the `DBA_` views, for every structure, user, role, membership and grant | the `ALL_` views; the roles from `USER_ROLE_PRIVS` and `ROLE_ROLE_PRIVS` | `SELECT_CATALOG_ROLE` or `SELECT ANY DICTIONARY` |
| PostgreSQL | the system catalog; the grants from the access control lists | the same catalog, under the conditions `information_schema` applies | nothing: every user may read the whole catalog |
| SQL Server | the catalog views | the same views, which show the user only what it may see | `VIEW DEFINITION` on the database |
| MySQL | `information_schema`; users, roles, memberships and grants from the schema `mysql` | `information_schema`, `APPLICABLE_ROLES`, `ROLE_*_GRANTS`, `SHOW GRANTS` | `SELECT, SHOW VIEW, TRIGGER ON *.*` |
| MariaDB | `information_schema`; users, roles, memberships and grants from the schema `mysql` | `information_schema`, `APPLICABLE_ROLES`, `SHOW GRANTS`, `SHOW GRANTS FOR` each active role | `SELECT, SHOW VIEW, TRIGGER, EXECUTE ON *.*` |
| H2, DuckDB | the catalog | the same | nothing |

Both rights on Oracle and the right on SQL Server only let a reader read metadata, no data. The
rights on MySQL and MariaDB let it read every row of every table as well, and on MariaDB run every
function and procedure: neither has a right that shows a reader the whole structure without them
(see [below](#the-rights-to-read-the-whole-database-on-mysql-and-mariadb)). A grant on a schema, a
database or the whole server is not read; on PostgreSQL the access control list of the database is
read as an object privilege.

### Oracle

A schema is a user. The `ALL_` views show a reader the objects it holds a right on; a reader that
may read the dictionary, and has no right on a table, sees nothing of the schemas of others there.
So `DATABASE` reads every structure from the `DBA_` views, not only the grants, and reads the tables
itself instead of through the JDBC driver, which reads `ALL_OBJECTS`. A `PUBLIC` synonym is no
table of a schema. A connection reads in `DATABASE` where every `DBA_` view the provider reads
answers; else in `USER`.

Every user may read `ALL_USERS`, which names every user: the schemas of `USER` are every user, as
in `DATABASE`, and those the user sees no object in hold nothing. The memberships of `USER` are
those of the user and of the roles it holds; Oracle shows no one, not even the owner of a role, the
memberships of other users.

The whole database is large: `SYS` alone owns thousands of tables and views, and a snapshot in
`DATABASE` of an otherwise empty Oracle Database Free reads about eleven thousand of them.

### PostgreSQL

The system catalog shows every schema, relation, routine, role and access control list to every
user, so every connection reads in the scope it asks for. Both scopes read the grants from the
access control lists of tables, columns, routines, sequences and the database, not from
`information_schema`, which shows only grants to or by a role of the reader, repeats a grant on a
table for every column, and lists the rights an owner has without a grant. A relation without an
access control list has the default one, on which only its owner holds rights: no grant is read for
it. The sequences are read from `pg_sequence`, as `information_schema.sequences` shows only those
the reader holds a right on.

`USER` reads the same catalog under the conditions of `information_schema`: a schema the user may
use (`USAGE`); in it the relations it owns, through a role or itself, or holds a right on; their
columns, keys, constraints, indexes, triggers and partitions; a foreign key only where both its
tables are visible; the routines it owns or may execute, the sequences and types it may use; the
grants to `PUBLIC` or to or by a role it has; its memberships and those of the roles it has; these
roles and the user. `PUBLIC` may execute a routine unless that was revoked, so every such routine
of a schema the user may use is visible.

### SQL Server

The database shows a user only the metadata of the objects it owns or holds a right on (metadata
visibility); the catalog views read the same in both scopes. `VIEW DEFINITION` on the database,
granted alone, shows every object, principal, membership and grant. Every user sees the name of
every schema: in `USER` the schemas are those holding an object the user sees. A `DENY` is read as
the privilege `DENY <permission>`. The grants on routines and sequences are object privileges.

### MySQL

A schema is a database, which the JDBC driver reports as a catalog. `information_schema` shows a
user the objects it holds a right on, through itself or through a role **active in its session**;
the provider does not change the session. A role becomes active in each session as the user's
default role (`SET DEFAULT ROLE`); without it, `USER` shows only what the user's own grants let it
see. The memberships of `USER` are all roles granted to the user, active or not.

`information_schema` lists no grant on a routine to the user; `USER` reads them from
`SHOW GRANTS FOR` the user's own account, which, unlike `SHOW GRANTS` without an account, does not
mix in the grants of its active roles. Those come from `ROLE_TABLE_GRANTS`, `ROLE_COLUMN_GRANTS` and
`ROLE_ROUTINE_GRANTS`. A grantee or grantor is named without its host, as the principals are.

### MariaDB

As MySQL, with two differences. `information_schema` shows no grant to a role, and MariaDB has no
`ROLE_*_GRANTS` views. `USER` reads the grants of the active roles from `SHOW GRANTS FOR` each
active role granted to the user, which its holder may run and which shows the grants of the roles
granted to it as well; for a role granted to that role in turn, which is active too, the user may
not run it. For these grants a line of `SHOW GRANTS` is read only where it grants rights on one
table or routine; a grant on every object, on every object of a schema, of a role or of a proxy is
passed over.

And `information_schema` shows the constraints of a table, `TABLE_CONSTRAINTS` and
`REFERENTIAL_CONSTRAINTS`, only to a user holding more than `SELECT` on it, and a check,
`CHECK_CONSTRAINTS`, only to a user holding a right on the whole schema. The primary keys and
unique constraints are read from `KEY_COLUMN_USAGE`, which shows them to every user holding a right
on the table; in `USER`, the foreign keys of a table the user may only select from, and the checks
of a schema it holds no right on as a whole, are missing.

### The rights to read the whole database on MySQL and MariaDB

`information_schema` shows a reader only the objects it holds a right on, and of these only part,
so the grant tables of the schema `mysql` alone are not the whole database: a reader that may read
them, and nothing else, sees every grant but no schema it holds no other right on. A connection
reads in `DATABASE` where it holds these rights on every object, `ON *.*`, which a DBA grants as

```sql
GRANT SELECT, SHOW VIEW, TRIGGER ON *.* TO catalog_reader;            -- MySQL
GRANT SELECT, SHOW VIEW, TRIGGER, EXECUTE ON *.* TO catalog_reader;   -- MariaDB
```

and as `scopeRequirement()` names them. With these, and no other right, a reader reads what `root`
reads. Without one of them it would read less:

| Right | Without it, `information_schema` shows the reader |
| --- | --- |
| `SELECT` | no column; no query of a view, which needs `SELECT` on the view as well as `SHOW VIEW`; on MySQL no key column, so no key; no function or procedure, which `SHOW_ROUTINE` on MySQL and `SHOW CREATE ROUTINE` on MariaDB 11.3 and later would show, but no column; on MariaDB no sequence, which is read by selecting from it. `SELECT` on every object covers the five grant tables. |
| `SHOW VIEW` | every view, but without its query |
| `TRIGGER` | no trigger |
| `EXECUTE`, MariaDB only | no column of a view that calls a stored function, also of many views of the schema `sys`: MariaDB finds the columns of a view by opening it. MySQL keeps them in its data dictionary. |

So no set of rights without `SELECT` shows the whole structure. On MariaDB a reader holding `SELECT`
alone sees no constraint in `TABLE_CONSTRAINTS`, so no foreign key and no check; `SHOW VIEW` or
`TRIGGER` shows them. `SHOW DATABASES` is not needed: a right on every object shows every schema,
an empty one too.

The rights count where they are granted to the account, to a role active in the session or to a
role granted to that role; the provider reads them from `SHOW GRANTS`, which shows all of them for
the session, and tries each of the five grant tables once besides. A role granted but not active
does not count. `ALL PRIVILEGES ON *.*` holds them all. On MySQL with `partial_revokes` on, a right
on every object revoked on a schema hides that schema from the reader: `SHOW GRANTS` shows the
revoke, and the connection reads in `USER`.

The rights are the same on MySQL 8.0, 8.4 and 9.7 and on MariaDB 10.4, 10.6, 10.11, 11.3, 11.4,
11.8 and 12.3, and each of them exists on every version of both. MySQL 5.7 keeps no
`mysql.role_edges`, so a connection to it reads in `USER` whatever rights it holds.

# Personal Finance Assistant
A small Scala 3 backend that demonstrates how to wire **Iron** refinement types
through **Skunk** for a personal-finance domain: users, bank accounts (via
TrueLayer), transactions, monthly analytics, and rule-based "ML" insights.

Domain invariants live in the types: a `Currency` is *always* a 3-letter ISO
code, an `Email` is *always* well-formed, an `AmountMinor` is *never*
`Long.MinValue`. Validation happens once, at the boundary (HTTP, TrueLayer,
or DB decode), and the rest of the code can trust the value.

## Stack

- Scala 3.9.0 — **braces-only** (`-no-indent` compiler flag)
- [Iron](https://github.com/Iltotore/iron) + `iron-skunk` + `iron-circe`
- [Skunk](https://typelevel.org/skunk/) (native Postgres protocol on Cats Effect)
- http4s (Ember server) + Circe
- Cats Effect 3, log4cats / logback

## Iron + Skunk highlights

Every domain value is an opaque newtype refined by an Iron constraint:

```scala
type Email = Email.T
object Email extends RefinedType[String, Not[Blank] & Match["^[^@\s]+@[^@\s]+\.[^@\s]+$"]]
```

Codecs derive from a base Skunk codec via `iron-skunk`'s `.refined[C]`:

```scala
val email: Codec[Email] =
  varchar(254).refined[EmailConstraint].imap(Email.assume)(_.value)
```

That means a malformed value coming back from Postgres is rejected at decode,
not three layers up — and you can't accidentally pass a `Currency` where an
`Email` is expected, even though both are `String` underneath.

## Running

1. Start a local Postgres (18 or newer, for `uuidv7()`; tested on 19) and create a database:
   ```bash
   createdb finance
   for f in src/main/resources/db/migration/V*.sql; do
     psql finance -v ON_ERROR_STOP=1 -f "$f" || break
   done
   ```

2. Export config and run:
   ```bash
   export DB_USER=postgres
   export DB_PASSWORD=postgres
   export DB_NAME=finance
   sbt run
   ```

   The server also needs `AUTH_PRIVATE_KEY_PEM`, `AUTH_PUBLIC_KEY_PEM`, `TRUELAYER_CLIENT_ID`,
   `TRUELAYER_CLIENT_SECRET` and `TRUELAYER_REDIRECT_URI`; see `AppConfig` for all settings.

3. Try the API:
   ```bash
   curl -X POST localhost:8080/auth/register \
     -H 'content-type: application/json' \
     -d '{"email":"a@b.co","displayName":"Ada","password":"correct horse"}'

   curl -H "Authorization: Bearer $TOKEN" localhost:8080/users/<uuid>/summary/2026-04
   curl -H "Authorization: Bearer $TOKEN" localhost:8080/users/<uuid>/insights
   ```

## Upgrading an existing database

For a database made from the old `db/schema.sql`, back it up (`pg_dump finance > backup.sql`), then:

1. Run `V2__transaction_external_ids.sql` with `psql finance -v ON_ERROR_STOP=1 -f <file>`. It locks
   the transactions table while it rewrites it.
2. Deploy the new release.
3. Once the old release is no longer running, run `V3__drop_old_account_key.sql` the same way.

Transactions already stored don't have the bank's id yet. The next sync fills it in for those of the
last 90 days, instead of storing them a second time.

## Tests

`sbt testFull` runs the repositories against PostgreSQL 19 in Docker, so Docker must be running.

## What's *not* in here

- A real ML model. `Insights` is rule-based; the interface is stable so a model can be swapped in without touching callers.

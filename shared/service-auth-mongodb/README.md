# Shared service accounts on MongoDB

`MongoAccountStorage` implements `AccountStorage` on one `MongoStore`. Initialize once before serving traffic:
`MongoAccounts.initialize(store)` prepares the store and ensures its collections and indexes, then records or
checks the layout in a writing unit. A service whose startup must commit the marker with its own writes calls
`store.direct.prepare()` and `MongoAccounts.prepareCollections(store)` outside the unit, then
`MongoAccounts.initializeLayout(view)` inside its startup unit. `MongoAccounts.reading` and `writing` use a service's existing unit;
accounts, the service's own writes and its `AccountEffects` then commit or roll back together. The same applies to
an installation through `MongoAccountStorage.checked`.

Declared fingerprints, browser sessions, tokens, imperative users, enrollments and preferences live in separate
collections. Sessions and tokens store digests, not the credential secrets. Secondary indexes find credentials by
digest or owner; the row stores check unique keys in the transaction's snapshot. The runtime's head fence keeps
those checks and the shared account logic serial across writers, even when they wrote different documents. The
adapter takes no separate owner lock. Reads use one snapshot. Session expiration uses the database clock of the
unit; the service's clock stamps issued tokens. Stored instants use BSON int64 microseconds and fields are read
strictly. Unencodable UTF-8 is refused, not rewritten. Writes count documents and index entries against the caller's
unit budget. MongoDB's document and transaction limits still apply.

Pass `MongoAccounts.preferenceDocuments(service, policy)` to `MongoRetrieval` so the index reads the same
preference documents through its own unit. Preference IDs use the service prefix and the exact account id's
SHA-256 key; even IDs containing NUL are supported. `MongoAccounts.imported(view, records)` takes a piece of a
shared account transfer; a refusal must end the caller's transaction. No MongoDB export is provided. The transfer
contract reads back the imported rows with a test-only observer.

```
nix develop .#chronicle --command bash shared/service-auth-mongodb/scripts/test-mongodb.sh
nix develop .#chronicle --command bash shared/retrieval-mongodb/scripts/test-mongodb.sh
```

The account lane owns its MongoDB replica set and PostgreSQL cluster; PostgreSQL supplies the migration source.
It runs the shared contracts unchanged, plus MongoDB row, concurrency and fault suites. The retrieval lane checks
visibility, due work and claim invalidation on this adapter's own documents.

`MongoAccountRaceSuite` covers overlapping declared sign-ins and installations, same-name sign-up, races on session,
token, enrollment and user keys, competing session pins and sign-outs, rollback of a losing `sessionEnded` write,
and both orders of imperative sign-in versus disabling. It also races two inserts of the layout document. The fault
and row suites cover lost commit replies and refused declared passwords, respectively. ClickHouse's
block, row-mirror, history compaction and ClickHouse HTTP refusal cases have no MongoDB equivalents: this adapter
writes BSON documents in server transactions, not blocks through HTTP. The ClickHouse-to-memory and
ClickHouse-to-ClickHouse transfer legs likewise have no equivalents because MongoDB is not a transfer source.

**MongoDB is NOT released in this revision: no server, command or hosting module of it serves an archive on MongoDB.**

# Chronicle on MongoDB: operator page

The [store table](../README.md#selecting-a-store) is the one statement of what each store is released for; this page
says what is true of MongoDB today, and the release of MongoDB fills it.

## Standing in this revision

| What the operator does | Answer today | Code |
|---|---|---|
| `storage: "mongodb"` with any verb of `chronicle-server` (`serve`, `serve-standby`, `migrate`, `reseed-claim-order`, `search-fill`, `search-verify`, `count-embedding-change`) | refused while the file is read, before any other member is read and before anything is contacted; exit 1 | `stage=config code=config` |
| `search-verify-held`, `collect-store` | not a verb of the shipped server: its usage, exit 1 | none |
| `migrate-store CONFIG run UUID` with a MongoDB target, Store or Files placement | refused before anything is frozen or opened at the target; exit 1 | `NotReady` |
| `smind.services.chronicle.storage = "mongodb"` (NixOS) or `smind.hm.services.chronicle.storage = "mongodb"` (Home Manager) | the host is refused by the module's release veto | assertion |

## Select and start

## Roles, commands, hosting and the scope rule

## MongoDB principal and denial recovery

## Offline transfer runbook

## Size and shape limits

## Diagnostic index: code and operator action

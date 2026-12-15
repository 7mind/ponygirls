**ClickHouse is NOT released in this revision: no server, command or hosting module of it serves an archive on ClickHouse.**

# Chronicle on ClickHouse: operator page

This page is the one statement of what this revision does with `storage: "clickhouse"` and with a ClickHouse target of
`migrate-store`; the [README](../README.md#selecting-a-store) states PostgreSQL and memory. The release of ClickHouse fills it.

## Standing in this revision

Can serve: no. Can import (`migrate-store` target): no. Can run a stopped command: no. Can reclaim: no.

| What the operator does | Answer today | Code |
|---|---|---|
| `storage: "clickhouse"` with any verb of `chronicle-server` (`serve`, `serve-standby`, `migrate`, `reseed-claim-order`, `search-fill`, `search-verify`, `count-embedding-change`) | refused while the file is read, before any other member is read and before anything is contacted; exit 1. The refusal names the work that remains: the archive index, embedding progress and session vector widths; second-space rules; checkpoint reuse precedence and cleanup of staged or obsolete rows; serving wiring | `stage=config code=config` |
| `search-verify-held`, `collect-store` | not a verb of the shipped server: its usage, exit 1 | none |
| `migrate-store CONFIG run UUID` with a ClickHouse target, Store or Files placement | refused before anything is frozen or opened at the target, for an empty archive too; exit 1. ClickHouse has its checked reopen, but no released opener and no rehearsal on a restored representative database. A completed successor is not served either: the serving selection stays refused | `NotReady` |
| `smind.services.chronicle.storage = "clickhouse"` (NixOS) or `smind.hm.services.chronicle.storage = "clickhouse"` (Home Manager) | the host is refused by the module's release veto | assertion |

## Select and start

## Roles, commands, hosting and the scope rule

## Offline transfer runbook

## Size and shape limits

## Diagnostic index: code and operator action

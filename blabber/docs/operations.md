# Blabber operations

See [Deployment](../README.md#deployment) for setup and [the ClickHouse storage](../README.md#the-storage-on-clickhouse)
for the remaining reasons it is not for production.

## ClickHouse collection

The serving writer runs a pass every ten minutes after the last pass finishes. It reclaims old superseded or
expired rows, tombstones and unnamed index stages, including stages in old vector dimensions. Look for
`blabber: collection` and the floors, conflicts, removed counts, `unfinished` and `ended` fields. Partial and failed
passes are not retried until the next interval. Shutdown waits for a pass already running, which can exceed the
stop timeout: the ten-minute cutoff is per mutation wait, not per pass.

Run `blabber-server collect-store CONFIG.json` for one pass on an already migrated ClickHouse store. It prints
`Collected.line`; if run beside a writer it may remove rows at the recorded floor without moving it. The pass needs
`ALTER DELETE` on `control` and the staged tables and `SELECT ON system.mutations`. The managed provider deliberately
withholds these: both paths name the missing grants and say that deleted data stays until they are granted. Serving
continues. Do not elevate the managed tenant identity; use an isolated server where collection is required. Stop
old binaries before upgrading to ClickHouse layout 4. See [Collection](../README.md#collection) for the horizons,
failure handling and disk-space implications.

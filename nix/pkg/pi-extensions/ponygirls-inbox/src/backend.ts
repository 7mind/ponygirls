import { statSync } from "node:fs";
import { PostgresInboxStore } from "./postgres.ts";
import { SqliteInboxStore, type RelationalInboxStore } from "./store.ts";

/** This choice belongs to the operator, never to a project or a session entry. */
export function openInboxStore(sqlitePath: string, postgresConfig: string | undefined): RelationalInboxStore {
	return postgresConfig === undefined ? new SqliteInboxStore(sqlitePath) : new PostgresInboxStore(postgresConfig);
}

export function storageKey(store: RelationalInboxStore, sqlitePath: string): string {
	if (store instanceof PostgresInboxStore) return `postgres:${store.storeIdentity()}`;
	// A database copy also copies its id. Distinguish files at the same path after a restore.
	const { dev, ino, birthtimeNs } = statSync(sqlitePath, { bigint: true });
	return `${store.storeIdentity()}:${dev}:${ino}:${birthtimeNs}`;
}

import { statSync } from "node:fs";
import { PostgresInboxStore } from "./postgres.ts";
import { InboxStoreError, SqliteInboxStore, type InboxStore, type RelationalInboxStore } from "./store.ts";

/** This choice belongs to the operator, never to a project or a session entry. */
export function openInboxStore(sqlitePath: string, postgresConfig: string | undefined): RelationalInboxStore {
	return postgresConfig === undefined ? new SqliteInboxStore(sqlitePath) : new PostgresInboxStore(postgresConfig);
}

/** One opener per extension. Polling should report a failed connection, not
 * synchronously attempt another PostgreSQL handshake on every terminal tick. */
export function inboxOpener(postgresConfig: string | undefined): (path: string) => RelationalInboxStore {
	let unavailable: InboxStoreError | null = null;
	return path => {
		if (unavailable !== null) throw unavailable;
		const store = openInboxStore(path, postgresConfig);
		if (postgresConfig !== undefined) {
			try { store.storeIdentity(); } catch (error) {
				store.close();
				unavailable = error instanceof InboxStoreError ? error : new InboxStoreError("storage", "PostgreSQL connection failed; /reload to reconnect");
				throw unavailable;
			}
		}
		return store;
	};
}

export function storageKey(store: InboxStore, sqlitePath: string): string {
	if (store instanceof PostgresInboxStore) return `postgres:${store.storeIdentity()}`;
	if (!(store instanceof SqliteInboxStore)) return `memory:${store.storeIdentity()}`;
	// A database copy also copies its id. Distinguish files at the same path after a restore.
	const { dev, ino, birthtimeNs } = statSync(sqlitePath, { bigint: true });
	return `${store.storeIdentity()}:${dev}:${ino}:${birthtimeNs}`;
}

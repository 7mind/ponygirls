import { readFileSync } from "node:fs";
import { MessageChannel, receiveMessageOnPort, Worker, type MessagePort } from "node:worker_threads";
import { InboxStoreError, RelationalInboxStore, type InboxDatabase, type InboxStatement, type Parameter, type Row } from "./store.ts";

// The inbox's synchronous port is also used during session transitions. Keep the
// driver's event loop off Pi's thread and bound the whole operation, not just SQL.
const OPERATION_MS = 4000;
const SCHEMA_VERSION = 1;
const COUNTERS = ["number", "revision", "marker_revision", "next"];

function decoded(row: Row): Row {
	for (const field of COUNTERS) {
		const value = row[field];
		if (typeof value !== "string") continue;
		const n = Number(value);
		if (!Number.isSafeInteger(n) || n < 1 || String(n) !== value) throw new InboxStoreError("schema", "Invalid PostgreSQL inbox counter");
		row[field] = n;
	}
	return row;
}

class PostgresDatabase implements InboxDatabase {
	private readonly worker: Worker;
	private readonly port: MessagePort;
	private readonly signal = new Int32Array(new SharedArrayBuffer(Int32Array.BYTES_PER_ELEMENT));
	private stopped = false;
	private deadline: number | null = null;
	private identity: string | null = null;

	constructor(configFile: string) {
		const { port1, port2 } = new MessageChannel();
		this.port = port1;
		this.worker = new Worker(new URL("./postgres-worker.mjs", import.meta.url), {
			execArgv: [], env: {}, transferList: [port2], workerData: { port: port2, signal: this.signal, configFile },
		});
		this.worker.on("error", () => this.close());
		this.worker.unref();
	}

	private query(sql: string, parameters: Parameter[]): Row[] {
		if (this.stopped) throw new InboxStoreError("storage", "PostgreSQL inbox connection lost; /reload to reconnect");
		const deadline = this.deadline ?? performance.now() + OPERATION_MS;
		if (deadline > performance.now()) {
			Atomics.store(this.signal, 0, 0);
			this.port.postMessage({ sql, parameters });
			// A delayed notify from the preceding response can wake this wait.
			// Only the new response's store to the signal proves completion.
			while (Atomics.load(this.signal, 0) === 0) {
				const remaining = deadline - performance.now();
				if (remaining <= 0 || Atomics.wait(this.signal, 0, 0, remaining) === "timed-out") break;
			}
			if (Atomics.load(this.signal, 0) === 1) {
				const reply = receiveMessageOnPort(this.port)?.message;
				if (Array.isArray(reply?.rows)) return reply.rows.map(decoded);
				if (reply?.error === "configuration") {
					this.close();
					throw new InboxStoreError("storage", "Invalid PostgreSQL inbox settings or credential file; check PI_INBOX_POSTGRES_CONFIG and /reload");
				}
				if (typeof reply?.error === "string" && /^[A-Z0-9]{5}$/.test(reply.error)) {
					throw new InboxStoreError("storage", `PostgreSQL inbox query failed (SQLSTATE ${reply.error})`);
				}
			}
		}
		this.close();
		throw new InboxStoreError("storage", "PostgreSQL inbox unavailable or deadline expired; check access and /reload");
	}

	private bounded<T>(operation: () => T): T {
		if (this.deadline !== null) return operation();
		this.deadline = performance.now() + OPERATION_MS;
		try { return operation(); } finally { this.deadline = null; }
	}

	private initialize(): string {
		if (this.identity !== null) return this.identity;
		try {
			this.query("BEGIN ISOLATION LEVEL READ COMMITTED", []);
			this.query("SELECT pg_advisory_xact_lock(hashtextextended('ponygirls.pi_inbox.install', 0))", []);
			const schema = this.query("SELECT pg_get_userbyid(nspowner) = current_user AS owned FROM pg_namespace WHERE nspname = 'pi_inbox'", [])[0];
			if (!schema) this.query(readFileSync(new URL("./postgres.sql", import.meta.url), "utf8"), []);
			else if (!schema.owned) throw new InboxStoreError("schema", "PostgreSQL inbox schema belongs to another role");
			const row = this.query("SELECT version, identity FROM pi_inbox.metadata WHERE singleton", [])[0];
			if (!row || row.version !== SCHEMA_VERSION || typeof row.identity !== "string" || !row.identity) {
				throw new InboxStoreError("schema", "Unsupported PostgreSQL inbox schema");
			}
			this.query("COMMIT", []);
			this.identity = row.identity;
			return row.identity;
		} catch (error) {
			this.close();
			throw error;
		}
	}

	private transaction<T>(write: boolean, operation: () => T): T {
		return this.bounded(() => {
			const id = this.initialize();
			this.query(write ? "BEGIN ISOLATION LEVEL READ COMMITTED" : "BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY", []);
			let result: T;
			try {
				// Reserve before reading an origin, sequence or revision. Rollback
				// also rolls back the generation, so readers never cache a phantom.
				if (write) this.metadata("UPDATE pi_inbox.metadata SET generation = generation + 1 WHERE singleton AND identity = $1 RETURNING generation", id);
				result = operation();
			} catch (error) {
				if (!this.stopped) {
					try { this.query("ROLLBACK", []); } catch { this.close(); }
				}
				throw error;
			}
			try { this.query("COMMIT", []); }
			catch (error) {
				this.close();
				if (write) throw new InboxStoreError("uncertain", "PostgreSQL commit was not confirmed; check the inbox before retrying");
				throw error;
			}
			return result;
		});
	}

	private metadata(sql: string, id: string): string {
		const generation = this.query(sql, [id])[0]?.generation;
		if (typeof generation !== "string") throw new InboxStoreError("schema", "PostgreSQL inbox identity changed; /reload before continuing");
		return generation;
	}

	prepare(sql: string): InboxStatement {
		let next = 0;
		const statement = sql.replaceAll("?", () => `$${++next}`);
		const all = (...args: Parameter[]) => this.bounded(() => {
			this.initialize();
			return this.query(statement, args);
		});
		return { all, get: (...args) => all(...args)[0], run: (...args) => { all(...args); } };
	}

	read<T>(operation: () => T): T { return this.transaction(false, operation); }
	write<T>(operation: () => T): T { return this.transaction(true, operation); }
	storeIdentity(): string { return this.bounded(() => this.initialize()); }
	generation(): string {
		return this.bounded(() => this.metadata("SELECT generation FROM pi_inbox.metadata WHERE singleton AND identity = $1", this.initialize()));
	}

	close(): void {
		if (this.stopped) return;
		this.stopped = true;
		this.port.close();
		void this.worker.terminate();
	}
}

export class PostgresInboxStore extends RelationalInboxStore {
	constructor(configFile: string) { super(new PostgresDatabase(configFile)); }
}

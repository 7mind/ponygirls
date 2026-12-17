import { execFileSync } from "node:child_process";
import { randomBytes } from "node:crypto";
import { existsSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { createServer } from "node:net";
import { once } from "node:events";
import { tmpdir } from "node:os";
import { isAbsolute, join } from "node:path";

// Own the cluster: tests never accept a database name, host, port or credentials.
export async function ownedPostgres() {
	const bin = process.env.PG_BIN;
	if (!bin || !isAbsolute(bin)) throw new Error("Set PG_BIN to the PostgreSQL 18 tools directory");
	const socket = createServer();
	socket.listen(0, "127.0.0.1");
	await once(socket, "listening");
	const address = socket.address();
	await new Promise<void>(resolve => socket.close(() => resolve()));
	if (!address || typeof address === "string") throw new Error("Expected a loopback port");
	const { port } = address;
	const root = mkdtempSync(join(tmpdir(), "pi-pg-"));
	const data = join(root, "cluster");
	const password = randomBytes(32).toString("base64url");
	const passwordFile = join(root, "password");
	const user = "fixture_owner";
	const pg = (program: string, args: string[], input?: string) => execFileSync(join(bin, program), args, {
		cwd: root, env: { HOME: root, LC_ALL: "C" }, timeout: 30000, input, stdio: ["pipe", "ignore", "inherit"],
	});
	const sql = (database: string, statement: string) => pg("psql", ["-X", "-v", "ON_ERROR_STOP=1", "-U", "fixture_admin", "-d", database,
		"-h", root, "-p", String(port)], statement);
	const stop = () => {
		if (existsSync(join(data, "postmaster.pid"))) pg("pg_ctl", ["-D", data, "-w", "-m", "fast", "stop"]);
		rmSync(root, { recursive: true, force: true });
	};
	try {
		writeFileSync(passwordFile, password, { mode: 0o600 });
		pg("initdb", ["-D", data, "-U", "fixture_admin", "--auth-local=trust", "--auth-host=scram-sha-256", "--no-sync", "--locale=C", "-E", "UTF8"]);
		pg("pg_ctl", ["-D", data, "-o", `-h 127.0.0.1 -p ${port} -k '${root}'`, "-l", join(root, "pg.log"), "-w", "start"]);
		sql("postgres", `CREATE ROLE ${user} LOGIN PASSWORD '${password}';`);
		return {
			stop,
			create() {
				const database = "fixture_" + randomBytes(8).toString("hex");
				sql("postgres", `CREATE DATABASE ${database} OWNER ${user};`);
				const path = join(root, database + ".json");
				const config = { version: 1, host: "127.0.0.1", port, user, database, passwordFile, caFile: null };
				writeFileSync(path, JSON.stringify(config), { mode: 0o600 });
				return { path, config, sql: (statement: string) => sql(database, statement) };
			},
		};
	} catch (error) {
		stop();
		throw error;
	}
}

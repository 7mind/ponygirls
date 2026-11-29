/**
 * Statements of the driver against the run's database, as the service's role over its own TCP address (the owned
 * fixture's database; `psql` of the fixture's PostgreSQL). Used to read what the server stored (index rows of a message)
 * and, in Q206's scenario, to make a message older than its room's retention. The password goes to `psql` through its
 * environment only.
 */
import { spawn } from "node:child_process";
import { readFileSync } from "node:fs";
import type { Database } from "./environment.ts";

export class Sql {
  constructor(private readonly database: Database, private readonly psql: string) {}

  /** Rows of a statement, each a list of text fields (`psql -At`, tab separated). Values pass as psql variables. */
  async rows(statement: string, variables: Record<string, string> = {}): Promise<string[][]> {
    const url = new URL(this.database.jdbcUrl.replace(/^jdbc:/, ""));
    const args = ["-X", "-q", "-At", "-F", "\t", "-v", "ON_ERROR_STOP=1", "-h", url.hostname, "-p", url.port, "-U", this.database.user, "-d", url.pathname.slice(1)];
    for (const [key, value] of Object.entries(variables)) args.push("-v", `${key}=${value}`);
    const child = spawn(this.psql, args, { stdio: ["pipe", "pipe", "pipe"],
      env: { PATH: process.env.PATH ?? "", PGPASSWORD: readFileSync(this.database.passwordFile, "utf8").trim(), PGCONNECT_TIMEOUT: "10" } });
    let out = "", err = "";
    child.stdout.on("data", (chunk: Buffer) => { out += chunk.toString("utf8"); });
    child.stderr.on("data", (chunk: Buffer) => { err += chunk.toString("utf8"); });
    child.stdin.end(statement);
    const code = await new Promise<number | null>((resolve) => child.once("close", resolve));
    if (code !== 0) throw new Error(`psql exited ${code}: ${err.split("\n")[0]}`);
    return out.split("\n").filter((line) => line !== "").map((line) => line.split("\t"));
  }
}

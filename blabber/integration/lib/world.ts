/**
 * What every scenario of a run shares: the environment the module rendered and the driver started, Chromium, the
 * run's secrets, statements against its database, and the run's accounts (README "Accounts of a run"). A scenario makes
 * its own rooms (`unique`), its own message bodies (`body`, registered as secrets: no text of a message reaches a printed
 * line or a journal) and its own browser profiles; the driver closes the profiles a scenario opened when it ends.
 */
import { randomBytes } from "node:crypto";
import type { Page } from "playwright-core";
import { Browsers, type Tab } from "./browser.ts";
import { Sql } from "./database.ts";
import type { Capture } from "./capture.ts";
import { DECLARED, type Environment } from "./environment.ts";
import { within } from "./deadline.ts";
import { Device, nextAddress, sessionClient } from "./http.ts";
import type { Journal } from "./journal.ts";
import type { Sessions } from "./pi.ts";
import type { ScriptedProvider } from "./provider.ts";
import type { RecordedEmbedding } from "./embedding.ts";
import type { Secrets } from "./secrets.ts";
import type { SessionClient } from "../../contract-suite/src/client.ts";

/** How long a failure's description waits for a page to answer (a page whose main thread is busy never does). */
const DESCRIBE_BOUND_MS = 5_000;

/** A native artifact of the measurement (`environment.nix`) and its CPU target, the packaging's cpuTarget: a named
 * baseline (`-march`) and the features added to it (`-H:CPUFeatures`). */
export interface NativeBuild { march: string; features: string[]; artifact: string }

/** Part C's measurement: the native artifact of the packaged executable (the packaging's default CPU target) and the one
 * built for the oldest baseline (`environment.nix`). */
export interface Baselines { packaged: NativeBuild; measured: NativeBuild;
  /** The output of the toolchain's `native-image -march=list`: each baseline and its CPU features. */
  marchList: string }

export class World {
  private tabs: Tab[] = [];
  private counter = 0;
  private reports: string[] = [];

  constructor(readonly env: Environment, readonly browsers: Browsers, readonly secrets: Secrets, readonly sql: Sql, readonly capture: Capture, private readonly tag: string,
    /** Part B: the scripted model provider and the run's Pi sessions (ended when the scenario ends). */
    readonly provider: ScriptedProvider, readonly sessions: Sessions,
    /** Part C: the scripted embedding endpoint the second rendering names; the two builds of the measurement. */
    readonly embedding: RecordedEmbedding, readonly baselines: Baselines) {}

  /** A line the driver prints under the scenario's own (a measurement's numbers: never a secret or a message text). */
  report(line: string): void { this.reports.push(line); }
  takeReports(): string[] { return this.reports.splice(0); }

  get origin(): string { return this.env.origin; }

  /** A room id (or account name) no other scenario of the run uses. */
  unique(prefix: string): string { this.counter += 1; return `${prefix}-${this.tag}-${this.counter}`; }

  /** A message body of the run: unique, invented, and a secret for every printed line. */
  body(words: string): string { return this.secrets.add(`${words} ${randomBytes(6).toString("hex")}`); }

  password(account: string): string {
    const password = this.env.passwords.get(account);
    if (password === undefined) throw new Error(`no password of ${account} in the run`);
    return password;
  }

  /** A new driver device (its own loopback address), signed out. */
  device(): Device { this.refuseAbandoned("a new device"); return new Device(this.origin, this.env.ports.listener, nextAddress(), this.secrets); }

  private abandonedBy: string | null = null;
  /** Counts abandonments: an acquisition begun before one and finished after it is disposed of (`tab`). */
  private abandonments = 0;
  /** The driver abandons the work of a scenario that passed its limit, as soon as the limit passes: new devices,
   * profiles, session clients and Pi sessions, and every command or start of the environment, refuse until `resume`. */
  abandon(scenario: string): void { this.abandonedBy = scenario; this.abandonments += 1; this.env.abandon(scenario); this.sessions.abandon(scenario); }
  resume(): void { this.abandonedBy = null; this.env.resume(); this.sessions.resume(); }
  private refuseAbandoned(what: string): void {
    if (this.abandonedBy !== null) throw new Error(`${what}: refused, the work of ${this.abandonedBy} is abandoned (it passed its limit)`);
  }

  /** A driver device signed in as a declared account (`alice`, `bob`) or the operator, through the account plane. */
  async signedIn(account: (typeof DECLARED)[number] | "operator"): Promise<Device> {
    const device = this.device();
    await device.signIn(account, this.password(account));
    return device;
  }

  /** A driver device holding the session of a browser profile (its cookie), for requests the page would make. */
  async deviceOf(tab: Tab): Promise<Device> {
    const device = this.device();
    const cookie = (await tab.context.cookies(this.origin)).find((entry) => entry.name === "blabber-dev");
    if (cookie === undefined) throw new Error("the profile holds no session");
    device.cookie = this.secrets.add(cookie.value);
    await device.read();
    return device;
  }

  /** A browser profile for the current scenario, closed when the scenario ends. */
  async tab(): Promise<Tab> {
    this.refuseAbandoned("a new profile");
    const abandonments = this.abandonments;
    const tab = await this.browsers.device();
    if (this.abandonments !== abandonments) {
      await tab.context.close().catch(() => undefined);
      throw new Error("a new profile: acquired after its scenario was abandoned (it passed its limit), closed at once");
    }
    this.tabs.push(tab);
    return tab;
  }

  /** A browser profile holding `device`'s session, its page at `hash`. */
  async signedInTab(device: Device, hash: string): Promise<Tab> {
    const tab = await this.tab();
    await this.browsers.adopt(tab.context, device);
    await this.browsers.open(tab.page, hash);
    return tab;
  }

  async open(page: Page, hash: string): Promise<void> { await this.browsers.open(page, hash); }

  session(token: string): SessionClient { this.refuseAbandoned("a session client"); return sessionClient(this.origin, this.env.ports.listener, token); }

  /** Page errors of every profile of the current scenario and the scripted provider's failures (none expected). */
  errors(): string[] { return [...this.provider.takeFailures(), ...this.tabs.flatMap((tab) => tab.errors)]; }

  /** For a failure: each open profile's state from fixed fields only (its path, the account its menu names, the live
   * indicator's state, counts of the login card, messages, hits, dialogs and alerts), never the page's text. */
  async describe(journal: Journal): Promise<void> {
    for (const [index, tab] of this.tabs.entries()) {
      for (const page of tab.context.pages()) {
        const path = URL.canParse(page.url()) ? new URL(page.url()).pathname : "(no address)";
        const fields = await within(page.evaluate(() => ({
          account: document.querySelector('button[aria-label^="Account: "]')?.getAttribute("aria-label")?.slice("Account: ".length) ?? null,
          indicator: document.querySelector("button.conn")?.getAttribute("data-state") ?? null,
          loginCards: document.querySelectorAll("form[data-account-login]").length,
          messages: document.querySelectorAll("[role=log] [data-seq]").length,
          hits: document.querySelectorAll("li[data-hit]").length,
          dialogs: document.querySelectorAll("[role=dialog]").length,
          alerts: document.querySelectorAll("[role=alert]").length,
        })), DESCRIBE_BOUND_MS, "not readable").catch(() => null);
        journal.failure(`profile ${index} ${path}: ${fields === null ? "(not readable)" : JSON.stringify(fields)}`);
      }
    }
  }

  /** What is left of a scenario after its end (none expected): open browser profiles, Pi sessions, commands of the
   * environment in progress. Counts only. */
  leftovers(): string[] {
    const left = { "browser profiles": this.browsers.browser.contexts().length + this.tabs.length, "Pi sessions": this.sessions.running, "commands of the environment": this.env.commandsRunning };
    return Object.entries(left).filter(([, count]) => count > 0).map(([what, count]) => `${count} ${what}`);
  }

  /** Ends every Pi session and closes every profile the scenario opened. */
  async endScenario(journal: Journal): Promise<void> {
    await this.sessions.endAll();
    for (const failure of this.provider.takeFailures()) journal.failure(`after the scenario's end: ${failure}`);
    for (const tab of this.tabs.splice(0)) await tab.context.close().catch(() => undefined);
  }
}

export interface Scenario {
  name: string;
  /** Part A: browsers and the server; B: real Pi sessions; C: the cutover, search by meaning, the measurement. */
  part: "A" | "B" | "C";
  /** The pass criterion, in the words of the design's U19 block. */
  criterion: string;
  run: (world: World, journal: Journal) => Promise<void>;
}

/** A scenario the block makes conditional on the run (the one: a real embedding endpoint, "run only if one is configured
 * for the run"). The driver has no way to configure one (the namespace has no outside network), so it is listed and
 * reported as not run with `notRun`, neither passed nor failed. */
export interface Conditional {
  name: string;
  part: "C";
  criterion: string;
  notRun: string;
}

/** An entry of `full`: a scenario with its stated limit (after which it fails and the next one runs), or a conditional
 * one. */
export type Listed = { kind: "scenario"; scenario: Scenario; limitMs: number } | { kind: "conditional"; scenario: Conditional };

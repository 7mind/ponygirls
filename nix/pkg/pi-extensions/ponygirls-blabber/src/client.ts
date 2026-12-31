/**
 * The Blabber client of an agent session: one method per route of wire
 * contract 0.2.0 (`blabber/models/current.baboon`) that the extension calls,
 * in the generated DTO classes. The HTTP implementation runs the shared client
 * contract suite (`blabber/contract-suite`) as its session client.
 */
import type { VersionInfo } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";
import type { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import type { Ack } from "@ponygirls/blabber-api/blabber/api/Ack.js";
import type { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import type { AttachResult } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import type { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import type { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import type { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import type { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import type { PullResult } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import type { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import type { HistoryResult } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import type { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import type { RosterResult } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";
import type { SearchCapabilities } from "@ponygirls/blabber-api/blabber/api/SearchCapabilities.js";
import type { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import type { SearchResult } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";

/** The contract version this client speaks. */
export const PROTOCOL_VERSION = "0.2.0";
/** `harness` of every participant this extension attaches, and the prefix of its session keys. */
export const HARNESS = "pi";

export function sessionKeyFor(sessionId: string): string {
  return `${HARNESS}:${sessionId}`;
}

/** Codes this client produces itself; every other code is the server's (`Failure.code`). */
export const CLIENT_CODE = {
  /** The request did not complete: connection failure, interrupted body, or the client deadline. */
  network: "network",
  /** The caller's signal ended the request. */
  aborted: "aborted",
  /** A response that is not the contract's UEBA value. */
  invalidResponse: "invalid-response",
  /** A redirect; credentials and bodies are never forwarded. */
  redirectRefused: "redirect-refused",
  /** The configured token (file) is unreadable or malformed. */
  invalidCredential: "invalid-credential",
  /** `GET /api/versions` does not list this client's version. */
  versionMismatch: "version-mismatch",
  /** A pull answered with a head below the session's cursor: the cursor is not of this room as it is now. */
  cursorNotOfRoom: "cursor-not-of-room",
} as const;

/**
 * The reasons of the contract (`Failure.reason`, ruling R27): a stable word for a refusal that a client must tell
 * apart. The extension shows a reason with the code and branches on none but `duplicateBody`, never on a message
 * text; a word it does not know is shown as it is.
 */
export const FAILURE_REASON = {
  duplicateBody: "duplicate-body",
  roomArchived: "room-archived",
  roomFull: "room-full",
  nickTaken: "nick-taken",
  sequenceExhausted: "sequence-exhausted",
  actorMismatch: "actor-mismatch",
  replyAudience: "reply-audience",
  recipientNotActive: "recipient-not-active",
} as const;

export class BlabberFailure extends Error {
  readonly code: string;
  /** The server's (or client's) message without the code. */
  readonly detail: string;
  /** HTTP status when a response was received. */
  readonly status: number | null;
  /** `Retry-After` of the response in milliseconds, when it was given in seconds. */
  readonly retryAfterMs: number | null;
  /** The server's `Failure.reason`; null when it gave none, and for every failure of this client. */
  readonly reason: string | null;

  constructor(code: string, detail: string, status: number | null, retryAfterMs: number | null, reason: string | null) {
    super(`${code}: ${detail}`);
    this.name = "BlabberFailure";
    this.code = code;
    this.detail = detail;
    this.status = status;
    this.retryAfterMs = retryAfterMs;
    this.reason = reason;
  }
}

export function clientFailure(code: string, detail: string): BlabberFailure {
  return new BlabberFailure(code, detail, null, null, null);
}

export interface BlabberClient {
  /** `GET /api/versions`; needs no credentials. */
  versions(signal: AbortSignal): Promise<VersionInfo>;
  /** The account and credential of the token, and the limits the server enforces (ruling R26). */
  whoami(signal: AbortSignal): Promise<Identity>;
  attach(request: AttachRequest, signal: AbortSignal): Promise<AttachResult>;
  detach(request: DetachRequest, signal: AbortSignal): Promise<Ack>;
  post(request: PostRequest, signal: AbortSignal): Promise<PostResult>;
  /** Long poll: settles when a message arrives, `waitMs` passes, or `signal` aborts (`aborted`). */
  pull(request: PullRequest, signal: AbortSignal): Promise<PullResult>;
  history(request: HistoryRequest, signal: AbortSignal): Promise<HistoryResult>;
  roster(request: RosterRequest, signal: AbortSignal): Promise<RosterResult>;
  /** Over the rooms of which the token's account is a member, or the room it names (owner decision Q208). */
  search(request: SearchRequest, signal: AbortSignal): Promise<SearchResult>;
  /** The search modes the server serves for room and for direct messages. */
  capabilities(signal: AbortSignal): Promise<SearchCapabilities>;
}

/**
 * An attach result must answer its request before its cursor becomes a
 * checkpoint and before anything is pulled under it: the requested room, the
 * requested nick under a handle of its owner, the requested acceptance
 * policy, and a cursor that is not beyond that room's head.
 */
export function requireCoherentAttach(request: AttachRequest, result: AttachResult): void {
  const refuse = (detail: string): never => {
    throw clientFailure(CLIENT_CODE.invalidResponse, `the attach result ${detail}`);
  };
  const participant = result.participant;
  if (result.room.id !== request.room) refuse("is for another room");
  if (participant.nick !== request.nick) refuse("is for another participant");
  // The owner part of the handle is the account the server authenticated; a checkpoint belongs to it.
  if (participant.owner === "" || participant.handle !== `${participant.owner}/${participant.nick}`) refuse("has a handle that is not its owner's");
  if (participant.accept !== request.accept) refuse("does not confirm the requested acceptance policy");
  // An agent session is always a participant of kind agent, with its identification.
  if (participant.kind !== ParticipantKind.Agent || participant.agent === undefined) refuse("is not a participant of kind agent");
  if (result.cursor > result.room.lastSeq) refuse("has a cursor beyond the head of its room");
}

/** The handle of a person: the nick `human` is reserved for the person of an account. */
export const PERSON_NICK = "human";

/**
 * A message must be one the contract can produce: a Chat message has a sender
 * and its kind, an actor that is the owner part of the sender, the
 * identification of an agent and none for a person, whose nick is `human`; a
 * System message has its event and is a room message.
 */
function messageFault(message: Message): string | null {
  if (message.kind === MessageKind.System) {
    if (message.event === undefined) return "holds a system message without its event";
    if (message.to.length > 0) return "holds a system message addressed to recipients";
    return null;
  }
  if (message.sender === undefined || message.senderKind === undefined) return "holds a chat message without its sender";
  if (message.event !== undefined) return "holds a chat message with an event";
  const slash = message.sender.indexOf("/");
  if (slash <= 0 || message.sender.slice(0, slash) !== message.actor) return "holds a chat message whose actor is not its sender's account";
  if (message.senderKind === ParticipantKind.Human) {
    if (message.agent !== undefined || message.sender !== `${message.actor}/${PERSON_NICK}`) return "holds a person's message that is not of the account's person";
  } else if (message.agent === undefined) return "holds an agent's message without its identification";
  return null;
}

/**
 * The messages of a pull or a history result: of the requested room, strictly
 * ascending above `floor`, none beyond `ceiling`, each one the contract can produce.
 */
function requireCoherentMessages(messages: readonly Message[], room: string, floor: number, ceiling: number, refuse: (detail: string) => never): void {
  let previous = floor;
  for (const message of messages) {
    if (message.room !== room) refuse("holds a message of another room");
    if (message.seq <= previous) refuse(`holds a message at or below ${floor === 0 ? "zero" : "the acknowledged sequence"}, or out of order`);
    if (message.seq > ceiling) refuse("holds a message beyond its bound");
    const fault = messageFault(message);
    if (fault !== null) refuse(fault);
    previous = message.seq;
  }
}

/**
 * A pull result must answer its request: messages of the requested room, in
 * strictly ascending order above `after`, none beyond `next`, at most `limit`
 * of them, and a count of left-out messages only on a full result. `next` may
 * pass messages that were left out or are not visible. A `next` below `after`
 * is the head of a room whose sequence does not reach the cursor: such an
 * answer delivers nothing (`cursorNotOfRoom` says what it means).
 */
export function requireCoherentPull(request: PullRequest, result: PullResult): void {
  const refuse = (detail: string): never => {
    throw clientFailure(CLIENT_CODE.invalidResponse, `the pull result ${detail}`);
  };
  if (result.next < request.after && (result.messages.length > 0 || result.omitted > 0)) refuse("delivers messages although its head is below the cursor");
  if (result.messages.length > request.limit) refuse("holds more messages than were asked for");
  // A truncated result is the newest `limit` messages; the ones left out lie between `after` and the first of them.
  if (result.omitted > 0) {
    const first = result.messages[0];
    if (first === undefined || result.messages.length !== request.limit) refuse("counts messages as left out without being full");
    else if (first.seq - request.after - 1 < result.omitted) refuse("counts more messages as left out than fit below its first one");
  }
  requireCoherentMessages(result.messages, request.room, request.after, result.next, refuse);
}

/** A coherent pull result whose head is below the cursor: the cursor is not of this room as it is now. */
export function cursorNotOfRoom(request: PullRequest, result: PullResult): boolean {
  return result.next < request.after;
}

/**
 * A history result must answer its request, checked like a pull result: the
 * requested room, strictly ascending, below `before`, at most `limit`, none
 * beyond the head it reports, each message one the contract can produce; for
 * a read with `before` or with neither bound, `next` equals `head`.
 */
export function requireCoherentHistory(request: HistoryRequest, result: HistoryResult): void {
  const refuse = (detail: string): never => {
    throw clientFailure(CLIENT_CODE.invalidResponse, `the history result ${detail}`);
  };
  if (request.after !== undefined) throw new Error("the extension reads history backwards only");
  if (result.messages.length > request.limit) refuse("holds more messages than were asked for");
  if (result.next !== result.head) refuse("has a cursor other than its head");
  const ceiling = request.before === undefined ? result.head : Math.min(result.head, request.before - 1);
  requireCoherentMessages(result.messages, request.room, 0, ceiling, refuse);
}

/** `countScope` of a search result (ruling R42): Lexical counts every match, Semantic and Hybrid their candidate window. */
export const COUNT_SCOPE = { exactMatches: "ExactMatches", candidateWindow: "CandidateWindow" } as const;

/**
 * A search result must answer its request before anything of it is shown: the requested mode with its count scope (a
 * ranking window exactly for Semantic and Hybrid), at most `limit` hits, each a Chat message the contract can produce,
 * of the named room when one was named, once, with a chunk inside its body, and a total that holds the page.
 */
export function requireCoherentSearch(request: SearchRequest, result: SearchResult): void {
  const refuse = (detail: string): never => {
    throw clientFailure(CLIENT_CODE.invalidResponse, `the search result ${detail}`);
  };
  if (result.mode !== request.mode) refuse("is of another mode");
  const lexical = request.mode === SearchMode.Lexical;
  if (result.countScope !== (lexical ? COUNT_SCOPE.exactMatches : COUNT_SCOPE.candidateWindow)) refuse("has a count scope its mode does not have");
  if (lexical !== (result.rankingLimit === undefined)) refuse("has a ranking window its mode does not have");
  if (result.hits.length > request.limit) refuse("holds more hits than were asked for");
  if (result.hits.length > 0 && result.total < BigInt(request.offset + result.hits.length)) refuse("counts fewer messages than it holds");
  const seen = new Set<string>();
  for (const hit of result.hits) {
    const message = hit.message;
    if (message.kind !== MessageKind.Chat) refuse("holds a message that is not a chat message");
    if (request.room !== undefined && message.room !== request.room) refuse("holds a message of another room");
    const fault = messageFault(message);
    if (fault !== null) refuse(fault);
    const key = `${message.room}\n${message.seq}`;
    if (seen.has(key)) refuse("holds a message twice");
    seen.add(key);
    if (hit.chunkStart > hit.chunkEnd || hit.chunkEnd > message.body.length) refuse("names a chunk outside its message");
  }
}

/** Capabilities must list Lexical for room messages: the contract serves it always. */
export function requireCoherentCapabilities(capabilities: SearchCapabilities): void {
  if (!capabilities.modes.includes(SearchMode.Lexical)) throw clientFailure(CLIENT_CODE.invalidResponse, "the capabilities do not list lexical search, which the contract serves always");
}

const VERSION_PATTERN = /^[0-9A-Za-z.+-]{1,32}$/;

/** Fails with `version-mismatch` unless the server lists this client's contract version. */
export async function requireSupportedVersion(client: BlabberClient, signal: AbortSignal): Promise<void> {
  const info = await client.versions(signal);
  if (!info.supported.includes(PROTOCOL_VERSION)) {
    const listed = info.supported.map((version) => (VERSION_PATTERN.test(version) ? version : "?")).join(", ");
    throw clientFailure(CLIENT_CODE.versionMismatch, `the server does not support contract ${PROTOCOL_VERSION} (it supports ${listed || "none"})`);
  }
}

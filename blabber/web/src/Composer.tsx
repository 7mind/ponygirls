import { useEffect, useId, useRef, useState, type KeyboardEvent, type ReactNode } from "react";
import type { Limits } from "@ponygirls/blabber-api/blabber/api/Limits.js";
import type { Participant } from "@ponygirls/blabber-api/blabber/api/Participant.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { isComposingEvent, isPrimaryPointerEvent, moveActiveIndex, resolveTabAcceptIndex, scrollOptionIntoView } from "ui-web/query-combobox.js";
import { UiIcon } from "./Masthead.tsx";
import { allowedRecipient, unsendable, type Draft, type RoomParticipation } from "./participation.ts";
import { roomHash } from "./router.ts";
import {
  bodyBytes, formatInt, isOwnAgent, listAlternatives, listNames, ownAgentsLines, ownerOf, personHandle, presenceWords, rateLimitWords, sendRefusalWords,
  tooLargeWords,
} from "./words.ts";

const SECOND_MS = 1000;
/** The byte counter appears from this fraction of `Limits.bodyBytes` (note N4: 7,168 of 8,192). */
const COUNTER_FROM = 7 / 8;
const R14_REASON = "a reply to a direct message can only be addressed to its participants";

export interface ComposerActions {
  setText(text: string): void;
  add(handle: string): void;
  remove(handle: string): void;
  unlink(): void;
  cancelReply(): void;
  /** The person chooses the room for a direct draft without recipients (P2). */
  chooseRoom(): void;
  /** `false` when the draft could not be sent. */
  send(): boolean;
}

export interface ComposerProps {
  room: string;
  account: string;
  limits: Limits;
  part: RoomParticipation;
  /** The roster (active and left). */
  participants: readonly Participant[];
  /** The server's `Retry-After` deadline of `say`, or `null`. */
  paced: number | null;
  offline: boolean;
  updateRequired: boolean;
  now: () => number;
  actions: ComposerActions;
  /** Set by the timeline's Reply: the text area takes the focus. */
  focusKey: number;
}

/** Re-renders every second while `until` is ahead (the waits of a `Retry-After`). */
function useTicking(until: number | null, now: () => number): void {
  const [, tick] = useState(0);
  const waiting = until !== null && now() < until;
  useEffect(() => {
    if (!waiting) return;
    const timer = window.setInterval(() => tick((value) => value + 1), SECOND_MS);
    return () => window.clearInterval(timer);
  }, [waiting, until]);
}

function displayNameOf(handle: string, participants: readonly Participant[]): string | null {
  const found = participants.find((participant) => participant.handle === handle && participant.kind === ParticipantKind.Human);
  return found === undefined || found.displayName === "" ? null : found.displayName;
}

/** A handle as the composer names it (choice 16, N6): the handle, a person's display name, "(you)". */
function Name({ handle, participants, account }: { handle: string; participants: readonly Participant[]; account: string }) {
  const display = displayNameOf(handle, participants);
  return <><span className="h-handle">{handle}</span>{display !== null && <> <span className="h-dname">{display}</span></>}{handle === personHandle(account) && <> <span className="h-you">(you)</span></>}</>;
}

/** The notes about the recipients of a reply (views 5e, 5f, 5t). */
function noteText(draft: Draft): string | null {
  const note = draft.note;
  if (note === null) return null;
  switch (note.kind) {
    case "unlinked": return `The reply link to #${note.seq} was removed: this is a new message, and any participant or the room can be addressed.`;
    case "left":
      if (!note.nobody) return note.left.length === 1
        ? `${note.left[0]!} took part but has left the room; it was taken out of the recipients.`
        : `${listNames(note.left)} took part but have left the room; they were taken out of the recipients.`;
      return `${note.left.length === 1 ? `${note.left[0]!}, the only other participant, has left the room` : `${listNames(note.left)}, the other participants, have left the room`}, so nobody is preset. ` +
        `Choose an active session or person of ${listAlternatives(note.parties)}, or send without the reply link.`;
  }
}

interface Candidate { handle: string; participant: Participant; available: boolean }

/** The composer (9.6, views 5a to 5w): recipients (the room, or chosen participants), the reply reference with the limits
 * of R14, the person's own agents (Q210, Q213), the text, the byte counter, Send; refusals in place. */
export function Composer({ room, account, limits, part, participants, paced, offline, updateRequired, now, actions, focusKey }: ComposerProps) {
  const draft = part.draft;
  const text = useRef<HTMLTextAreaElement>(null);
  const input = useRef<HTMLInputElement>(null);
  const listRef = useRef<HTMLUListElement>(null);
  const composing = useRef(false);
  const listId = useId();
  const [query, setQuery] = useState("");
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState<number | null>(0);
  useTicking(paced, now);
  useEffect(() => { if (focusKey > 0) text.current?.focus(); }, [focusKey]);

  const reply = draft.reply;
  const restricted = reply !== null && reply.parties !== null;
  const you = personHandle(account);
  const full = draft.to.length >= limits.recipients;
  const trimmed = query.trim().toLowerCase();
  const candidates: Candidate[] = participants
    .filter((participant) => participant.presence !== Presence.Left && participant.handle !== you && !draft.to.includes(participant.handle))
    .filter((participant) => trimmed === "" || participant.handle.toLowerCase().includes(trimmed) || participant.displayName.toLowerCase().includes(trimmed))
    .map((participant) => ({ handle: participant.handle, participant, available: allowedRecipient(participant.handle, reply) }));
  const selectableItems = candidates.map((candidate) => ({ disabled: !candidate.available }));
  const firstAvailable = candidates.findIndex((candidate) => candidate.available);
  const activeIndex = active !== null && active >= 0 && active < candidates.length && candidates[active]!.available
    ? active
    : (firstAvailable >= 0 ? firstAvailable : null);
  const shownOpen = open && !full && candidates.length + (restricted ? 1 : 0) > 0;
  const activeHandle = activeIndex !== null ? candidates[activeIndex]!.handle : null;
  const optionId = (index: number) => `${listId}-opt-${index}`;
  const activeOptionDomIndex = activeIndex !== null ? activeIndex + (restricted ? 1 : 0) : null;

  useEffect(() => {
    if (shownOpen && activeOptionDomIndex !== null) scrollOptionIntoView(listRef.current, activeOptionDomIndex);
  }, [shownOpen, activeOptionDomIndex]);

  const choose = (handle: string) => { actions.add(handle); setQuery(""); setActive(0); input.current?.focus(); };
  const pickerKeys = (event: KeyboardEvent<HTMLInputElement>) => {
    if (isComposingEvent(event, composing.current)) return;
    if (event.key === "ArrowDown" || event.key === "ArrowUp") {
      event.preventDefault();
      setOpen(true);
      const next = moveActiveIndex(activeIndex, event.key === "ArrowDown" ? 1 : -1, selectableItems);
      setActive(next);
    } else if (event.key === "Tab" && !event.shiftKey && !event.ctrlKey && !event.metaKey && !event.altKey && shownOpen) {
      const idx = resolveTabAcceptIndex(selectableItems, trimmed !== "" ? activeIndex : null, trimmed !== "");
      if (idx !== null && candidates[idx]?.available) {
        event.preventDefault();
        choose(candidates[idx]!.handle);
      }
    } else if (event.key === "Enter") {
      event.preventDefault();
      if (shownOpen && activeHandle !== null) choose(activeHandle);
    } else if (event.key === "Escape" && shownOpen) {
      event.preventDefault();
      event.stopPropagation();
      setOpen(false);
    } else if (event.key === "Escape" && reply !== null) {
      // Escape closes the list first, then clears the reply reference (9.10).
      event.preventDefault();
      actions.cancelReply();
    } else if (event.key === "Backspace" && query === "" && draft.to.length > 0) actions.remove(draft.to.at(-1)!);
  };

  const bytes = bodyBytes(draft.text);
  const blocked = unsendable(draft, limits, paced, now());
  const disabled = offline || updateRequired || blocked !== null;
  const why = offline ? "Offline: your draft is kept" : updateRequired ? "Reload to update"
    : blocked?.kind === "choose-recipient" ? (restricted ? "Choose a recipient" : "Choose a recipient, or the room") : null;
  const left = draft.to.filter((handle) => !participants.some((participant) => participant.handle === handle && participant.presence !== Presence.Left));
  const error = blocked?.kind === "paced" ? rateLimitWords(limits, blocked.until, now())
    : blocked?.kind === "too-large" ? tooLargeWords(blocked.bytes, limits)
    : blocked?.kind === "too-many" ? `At most ${limits.recipients} recipients.`
    // A rate limit's words last as long as its wait.
    : part.refusal !== null && !(part.refusal.refusal.kind === "rate-limited" && now() >= part.refusal.refusal.retryAt)
      ? sendRefusalWords(part.refusal.refusal, part.refusal.send.body, limits, left, now()) : null;
  const own = ownAgentsLines(draft.to, !restricted, participants, account);
  const note = noteText(draft);
  const parties = reply?.parties ?? [];

  const send = () => { if (!disabled && actions.send()) text.current?.focus(); };
  const textKeys = (event: KeyboardEvent<HTMLTextAreaElement>) => {
    // Choice 6: Enter sends, Shift+Enter makes a new line; Enter during composition (IME) does not send.
    if (event.key === "Enter" && !event.shiftKey && !event.nativeEvent.isComposing && event.keyCode !== 229) { event.preventDefault(); send(); }
    else if (event.key === "Escape" && reply !== null) { event.preventDefault(); actions.cancelReply(); }
  };

  // P2: a direct draft without recipients is not the room; the room is chosen explicitly. A label that holds the room id
  // is cut where the row ends; its title holds the id whole.
  const roomLabel = `Room: everyone in ${room}`, chooseLabel = `Choose the room: everyone in ${room}`;
  const roomChip = restricted
    ? <span className="chip to-room is-unavailable" aria-disabled="true" title={`Not available: ${R14_REASON}`}><UiIcon name="hash" small />Room: not available for a reply to a direct message</span>
    : draft.direct
      ? <button type="button" className="chip to-room to-room-choose" title={chooseLabel} onClick={actions.chooseRoom}><UiIcon name="hash" small /><span className="truncate">{chooseLabel}</span></button>
      : <span className="chip chip-accent to-room" title={roomLabel}><UiIcon name="hash" small /><span className="truncate">{roomLabel}</span></span>;
  const placeholder = full ? `At most ${limits.recipients} recipients` : restricted ? `Add a participant of ${listNames(parties)}` : draft.to.length > 0 ? "Add another recipient" : "Add a recipient to send directly";
  const option = (candidate: Candidate, index: number): ReactNode => {
    const participant = candidate.participant;
    const person = participant.kind === ParticipantKind.Human;
    return <li key={candidate.handle} role="option" id={optionId(index)} aria-selected={candidate.available && index === activeIndex}
      aria-disabled={candidate.available ? undefined : true} className={candidate.available ? undefined : "is-unavailable"}
      onPointerDown={(event) => {
        if (!isPrimaryPointerEvent(event)) return;
        event.preventDefault();
        if (candidate.available) choose(candidate.handle);
      }}>
      <span className="h-handle">{candidate.handle}</span>{person && participant.displayName !== "" && <> {participant.displayName}</>}
      {isOwnAgent(candidate.handle, account) && <> <span className="chip chip-yours">yours</span></>}
      <span>{candidate.available ? `${person ? "person" : participant.agent?.harness ?? "agent"} · ${presenceWords(participant)}` : `not available: ${ownerOf(candidate.handle)} did not take part in #${reply!.seq}`}</span>
    </li>;
  };

  return <form className="composer" aria-label="Write a message" data-composer="" onSubmit={(event) => { event.preventDefault(); send(); }}>
    {reply !== null && <div className="composer-reply"><UiIcon name="arrow-up" small />
      <span className="grow truncate">Replying to <a href={roomHash(room, reply.seq)}>#{reply.seq}</a> <Name handle={reply.sender} participants={participants} account={account} />: <span className="muted">{reply.firstLine}</span></span>
      {restricted && <button type="button" className="btn btn-sm btn-ghost" onClick={actions.unlink}>Send without the reply link</button>}
      <button type="button" className="btn btn-ghost btn-sm btn-icon" aria-label="Cancel reply (Escape)" onClick={actions.cancelReply}><UiIcon name="x" small /></button></div>}
    <div className={shownOpen ? "composer-to is-open" : "composer-to"}>
      <span className="composer-label" id={`${listId}-to`}>To</span>
      <div className="to-chips">{draft.to.length === 0 ? roomChip : draft.to.map((handle) => <span key={handle} className="chip to-chip" data-recipient={handle}>
        <Name handle={handle} participants={participants} account={account} />
        <button type="button" className="chip-x" aria-label={`Remove ${handle} from recipients`} onClick={() => actions.remove(handle)}><UiIcon name="x" small /></button></span>)}</div>
      <input ref={input} className="to-input" type="text" role="combobox" aria-labelledby={`${listId}-to`} aria-autocomplete="list" aria-expanded={shownOpen}
        aria-controls={listId} aria-activedescendant={shownOpen && activeIndex !== null ? optionId(activeIndex) : undefined} placeholder={placeholder}
        value={query} disabled={full} autoComplete="off" spellCheck={false}
        onCompositionStart={() => { composing.current = true; }}
        onCompositionEnd={() => { composing.current = false; }}
        onChange={(event) => { setQuery(event.target.value); setOpen(true); setActive(0); }} onFocus={() => setOpen(true)} onBlur={() => setOpen(false)} onKeyDown={pickerKeys} />
      {shownOpen && <div className="query-suggest to-suggest">
        <ul ref={listRef} role="listbox" id={listId} aria-label="Participants">
          {restricted && <li role="option" id={`${listId}-room`} aria-selected={false} aria-disabled={true} className="is-unavailable"><span className="h-handle">Room: everyone in {room}</span> <span>not available: {R14_REASON}</span></li>}
          {candidates.map(option)}
        </ul>
        <footer><span><kbd className="kbd">↑↓</kbd> choose</span><span><kbd className="kbd">⏎</kbd> add</span><span><kbd className="kbd">esc</kbd> close</span></footer>
      </div>}
    </div>
    {restricted && <p className="composer-note composer-r14"><UiIcon name="lock" small /><span>A reply to a direct message can only go to the accounts that took part ({listNames(parties)}): their active sessions and persons. Nobody else and not the room. "Send without the reply link" lifts this.</span></p>}
    {note !== null && <p className="composer-note" data-note={draft.note!.kind}><UiIcon name="info" small /><span>{note}</span></p>}
    {own.line !== null && <p className="composer-own" role="note"><UiIcon name="alert" small /><span>{own.line}</span></p>}
    {own.states.map((state) => <p key={state.text} className={state.attention ? "composer-own composer-held" : "composer-note"} role="note"><UiIcon name={state.attention ? "alert" : "info"} small /><span>{state.text}</span></p>)}
    <textarea ref={text} className="textarea composer-text" rows={2} aria-label="Message" placeholder={draft.direct ? "Direct message" : `Message ${room}`}
      value={draft.text} onChange={(event) => actions.setText(event.target.value)} onKeyDown={textKeys} />
    {error !== null && <div className="field-error composer-error" role="alert"><UiIcon name="alert" small />{error}</div>}
    <div className="composer-foot">
      <span className="hint">Enter sends · Shift+Enter: new line · Markdown</span>
      {bytes >= limits.bodyBytes * COUNTER_FROM && <span className={bytes > limits.bodyBytes ? "byte-count is-over" : "byte-count"} aria-live="polite">{formatInt(bytes)} / {formatInt(limits.bodyBytes)} bytes</span>}
      {why !== null && <span className="composer-why"><UiIcon name="alert" small />{why}</span>}
      <button type="submit" className="btn btn-primary" disabled={disabled}>Send</button>
    </div>
  </form>;
}

/** The composer replaced (choice 2, views 5n and 5o): "Join to post" with Join…, or the archived room. */
export function ComposerReplaced({ kind, join, unarchive }: { kind: "join" | "archived"; join(): void; unarchive: (() => void) | null }) {
  if (kind === "archived") return <div className="composer composer-replaced" role="region" aria-label="Composer"><UiIcon name="archive" />
    <span className="grow">This room is archived. Its history stays readable; nobody can post or join.</span>
    {unarchive !== null && <button type="button" className="btn" onClick={unarchive}>Unarchive…</button>}</div>;
  return <div className="composer composer-replaced" role="region" aria-label="Composer"><UiIcon name="info" />
    <span className="grow">Join to post. Joining makes you visible in the roster and addressable by every agent in this room.</span>
    <button type="button" className="btn btn-primary" onClick={join}>Join…</button></div>;
}

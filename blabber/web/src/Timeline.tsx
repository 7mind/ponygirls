import { Fragment, useLayoutEffect, useRef, useState, type ReactNode } from "react";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { SystemEvent } from "@ponygirls/blabber-api/blabber/api/SystemEvent.js";
import { UiIcon } from "./Masthead.tsx";
import { CopyButton, MessageBody } from "./MessageBody.tsx";
import { RetryButton } from "./Retry.tsx";
import { roomHash } from "./router.ts";
import { dayLabel, localDay, localTime, personHandle, utcTitle } from "./words.ts";
import type { TimelineView } from "./workspace.ts";

/** Distance from the bottom within which the reader counts as following the newest messages. */
const BOTTOM_SLACK_PX = 32;
/** Distance from the top at which older messages are read. */
const OLDER_TRIGGER_PX = 240;

export interface Names {
  /** The signed-in account. */
  account: string;
  /** Display names of people by handle, from the roster. */
  displayName(handle: string): string | null;
}

function Time({ iso }: { iso: string }) {
  return <time className="msg-time" dateTime={iso} title={utcTitle(iso)}>{localTime(iso)}</time>;
}

function Handle({ handle, names, you }: { handle: string; names: Names; you: boolean }) {
  return <><span className="h-handle">{handle}</span>{you && handle === personHandle(names.account) && <> <span className="h-you">(you)</span></>}</>;
}

function SystemLine({ message }: { message: Message }) {
  const text = message.event === SystemEvent.Topic
    ? <><strong>{message.sender ?? message.actor}</strong> set the topic: {message.body}</>
    : message.event === SystemEvent.Archived ? <>archived by <strong>{message.actor}</strong></> : <>unarchived by <strong>{message.actor}</strong></>;
  return <div className="sys-line" role="note" data-seq={message.seq}><span className="sys-text">{text}</span><span className="sys-meta"><Time iso={message.createdAt} /> · #{message.seq}</span></div>;
}

/** What the timeline offers on messages: Reply (when the person may post), and the outlook lines of confirmed sends. */
export interface MessageActions {
  /** `null`: the person may not post here (not joined, an archived room). */
  reply: ((seq: number) => void) | null;
  /** The outlook line of a message this page sent and had confirmed, by its sequence. */
  outlooks: ReadonlyMap<number, string>;
}

/** One Chat message (choices 7, 11, 15, 16; N6, N8, N9). No Reply on a message only the administrator's switch shows. */
function ChatMessage({ message, room, names, others, target, actions }: { message: Message; room: string; names: Names; others: boolean; target: boolean; actions: MessageActions }) {
  const sender = message.sender ?? message.actor;
  const direct = message.to.length > 0;
  const you = personHandle(names.account);
  const person = message.senderKind === ParticipantKind.Human;
  const displayName = person ? names.displayName(sender) : null;
  return <article className="msg" data-seq={message.seq} data-direct={direct} data-mine={sender === you} data-to-you={message.to.includes(you)}
    data-others={others ? "true" : undefined} data-target={target ? "true" : undefined} aria-current={target ? "location" : undefined}
    aria-label={`${sender}${direct ? ", direct" : ""}`}>
    {target && <p className="msg-linked"><UiIcon name="link" small />Linked message</p>}
    <header className="msg-head">
      <span className="msg-who"><span className="h-handle">{sender}</span>{displayName !== null && displayName !== "" && <span className="h-dname">{displayName}</span>}{sender === you && <span className="h-you">(you)</span>}
        {person ? <span className="chip chip-person">person</span> : <span className="chip chip-outline chip-harness">{message.agent?.harness ?? "agent"}</span>}</span>
      {direct
        ? <span className="msg-to"><span className="chip chip-direct"><UiIcon name="mail" small />direct</span> → {message.to.map((handle, index) => <Fragment key={handle}>{index > 0 && ", "}<Handle handle={handle} names={names} you /></Fragment>)}</span>
        : <span className="msg-to">→ room</span>}
      {message.replyTo !== undefined && <a className="msg-reply" href={roomHash(room, message.replyTo)}><UiIcon name="arrow-up" small />reply to #{message.replyTo}</a>}
      {others && <span className="chip chip-warn">not addressed to you</span>}
      <span className="msg-meta"><Time iso={message.createdAt} /> · <a className="msg-seq" href={roomHash(room, message.seq)} aria-label={`Link to message ${message.seq}`}>#{message.seq}</a></span>
      <span className="msg-actions">{actions.reply !== null && !others && <button type="button" className="btn btn-ghost btn-sm" aria-label={`Reply to message ${message.seq}`} onClick={() => actions.reply!(message.seq)}>Reply</button>}
        <CopyButton text={() => new URL(roomHash(room, message.seq), location.href).href} label={`Copy link to message ${message.seq}`} done="Link copied" icon="link" /></span>
    </header>
    <div className="msg-body"><MessageBody text={message.body} /></div>
    {actions.outlooks.has(message.seq) && <p className="msg-outlook"><UiIcon name="check" small />{actions.outlooks.get(message.seq)}</p>}
  </article>;
}

function Item({ message, room, names, others, target, actions }: { message: Message; room: string; names: Names; others: boolean; target: boolean; actions: MessageActions }) {
  return message.kind === MessageKind.System ? <SystemLine message={message} /> : <ChatMessage message={message} room={room} names={names} others={others} target={target} actions={actions} />;
}

/** A message the person sent that the timeline does not hold (yet): sending (5g), not confirmed with Retry (5h, N2),
 * refused while the composer held another draft, or confirmed before the timeline read it. */
export interface PendingView {
  requestId: string;
  to: readonly string[];
  body: string;
  replyTo: number | null;
  /** `uncertain.refused`: a refusal of a retry that does not establish the first attempt's fate (R54), in words. */
  /** `refused.retryable`: an earlier attempt was uncertain and may still be stored (P3): Retry stays. */
  state: { kind: "sending" } | { kind: "uncertain"; answered: boolean; refused: string | null } | { kind: "refused"; words: string; retryable: boolean } | { kind: "sent"; outlook: string };
}

export interface PendingActions {
  retry(requestId: string): void;
  dismiss(requestId: string): void;
  /** The person's explicit action: the card's text into the (empty) composer; `null` while the composer holds a draft. */
  takeBack: ((requestId: string) => void) | null;
  /** The server's `Retry-After` deadline of `say`: Retry waits for it. */
  retryAt: number | null;
  now: () => number;
}

function CopyText({ text }: { text: string }) {
  const [status, setStatus] = useState("");
  const copy = async () => {
    try { await navigator.clipboard.writeText(text); setStatus("Text copied"); } catch { setStatus("Clipboard unavailable. Select and copy the text manually."); }
  };
  return <><button type="button" className="btn btn-sm btn-ghost" onClick={() => void copy()}>Copy text</button><span className="sr-only" role="status">{status}</span></>;
}

function PendingMessage({ pending, room, names, actions }: { pending: PendingView; room: string; names: Names; actions: PendingActions }) {
  const you = personHandle(names.account);
  const direct = pending.to.length > 0;
  const state = pending.state;
  return <article className="msg" data-state={state.kind === "sent" ? "stored" : state.kind === "sending" ? "pending" : state.kind} data-request={pending.requestId} data-direct={direct} data-mine="true"
    aria-label={`${you}${direct ? ", direct" : ""}`}>
    <header className="msg-head">
      <span className="msg-who"><span className="h-handle">{you}</span><span className="h-you">(you)</span><span className="chip chip-person">person</span></span>
      {direct
        ? <span className="msg-to"><span className="chip chip-direct"><UiIcon name="mail" small />direct</span> → {pending.to.map((handle, index) => <Fragment key={handle}>{index > 0 && ", "}<Handle handle={handle} names={names} you /></Fragment>)}</span>
        : <span className="msg-to">→ room</span>}
      {pending.replyTo !== null && <a className="msg-reply" href={roomHash(room, pending.replyTo)}><UiIcon name="arrow-up" small />reply to #{pending.replyTo}</a>}
    </header>
    <div className="msg-body"><MessageBody text={pending.body} /></div>
    {state.kind === "sending" && <p className="msg-state" role="status"><span className="spinner" aria-hidden="true" />Sending…</p>}
    {state.kind === "uncertain" && <div className="notice notice-warn msg-uncertain" role="alert"><UiIcon name="alert" /><div className="grow"><div className="notice-title">Not confirmed</div>
      {state.answered ? "The server's answer did not confirm the message; the server may have stored it." : "The connection failed after the message was sent; the server may have stored it."} Retry sends the same message again and cannot post it twice.
      {state.refused !== null && <p className="msg-refused-retry">The last retry was refused: {state.refused}</p>}
      <div className="notice-actions"><RetryButton retryAt={actions.retryAt} now={actions.now} onClick={() => actions.retry(pending.requestId)} /><CopyText text={pending.body} /></div></div></div>}
    {state.kind === "refused" && <div className="notice notice-danger msg-uncertain" role="alert"><UiIcon name="alert" /><div className="grow"><div className="notice-title">Not sent</div>{state.words}
      {state.retryable && <p className="msg-refused-retry">An earlier attempt may still have been stored: Retry sends the same message again and cannot post it twice.</p>}
      <div className="notice-actions">{state.retryable && <RetryButton retryAt={actions.retryAt} now={actions.now} onClick={() => actions.retry(pending.requestId)} />}
        <CopyText text={pending.body} />
        {actions.takeBack !== null && <button type="button" className="btn btn-sm btn-ghost" onClick={() => actions.takeBack!(pending.requestId)}>Put back into the composer</button>}
        <button type="button" className="btn btn-sm btn-ghost" onClick={() => actions.dismiss(pending.requestId)}>Dismiss</button></div></div></div>}
    {state.kind === "sent" && <p className="msg-outlook"><UiIcon name="check" small />{state.outlook}</p>}
  </article>;
}

export interface TimelineProps {
  room: string;
  view: TimelineView;
  names: Names;
  /** The "Direct only" filter (choice 7). */
  directOnly: boolean;
  retentionDays: number | null;
  loadOlder(): void;
  actions: MessageActions;
  /** The person's messages that the timeline does not hold, oldest first. */
  pending: readonly PendingView[];
  pendingActions: PendingActions;
  /** The person's read mark (`RoomEntry.readSeq`) while joined; `null` otherwise (no read mark moves). */
  readFrom: number | null;
  /** Every message above the read mark up to `seq` had its row in the viewport (P6): the read mark may move to it. */
  displayed(seq: number): void;
}

/**
 * The timeline (design 9.5): oldest first; the view follows new messages while the reader is at the bottom, stays put
 * while the reader has scrolled up (and offers the pill, choice 5), and keeps the first visible message in place when
 * older messages arrive above it. A log region that is announced only while the reader follows.
 */
export function Timeline({ room, view, names, directOnly, retentionDays, loadOlder, actions, pending, pendingActions, readFrom, displayed }: TimelineProps) {
  const scroller = useRef<HTMLDivElement>(null);
  const following = useRef(true);
  const [fresh, setFresh] = useState(0);
  const [scrolledUp, setScrolledUp] = useState(false);
  const target = view.target !== null && view.target.found ? view.target.seq : null;
  // A linked message is shown whatever the filter: the link was followed to see it.
  const shown = directOnly ? view.messages.filter((message) => message.to.length > 0 || message.seq === target) : view.messages;
  const pendingShown = directOnly ? pending.filter((entry) => entry.to.length > 0) : pending;
  const first = shown[0]?.seq ?? null, last = shown.at(-1)?.seq ?? null;
  const before = useRef<{ first: number | null; last: number | null; height: number; top: number; positioned: boolean; pending: number; directOnly: boolean }>({ first: null, last: null, height: 0, top: 0, positioned: false, pending: 0, directOnly });
  /** The sequences whose rows have been in the viewport of a visible tab (this generation of the room's data). */
  const seen = useRef(new Set<number>());

  /** P6: the rows in the viewport now count as displayed; the read mark may move to the highest sequence below which
   * every message the server returned above the mark was displayed. A message the filter hides was not. A row that only
   * the administrator's switch shows is neither needed nor a target: the mark is what it would be without the switch. The
   * mark never passes a region the page has not read: it moves only once the loaded rows reach back to it (a row at or
   * below it) or the start of the history. */
  const observe = () => {
    const element = scroller.current;
    if (element === null || readFrom === null || document.visibilityState !== "visible") return;
    const box = element.getBoundingClientRect();
    for (const row of element.querySelectorAll<HTMLElement>("[data-seq]")) {
      const rect = row.getBoundingClientRect();
      if (rect.bottom > box.top && rect.top < box.bottom && rect.height > 0) seen.current.add(Number(row.dataset.seq));
    }
    let upTo: number | null = null;
    const oldest = view.messages[0];
    const reachesMark = view.startReached || (oldest !== undefined && oldest.seq <= readFrom);
    for (const message of reachesMark ? view.messages : []) {
      if (message.seq <= readFrom || view.others.has(message.seq)) continue;
      if (!seen.current.has(message.seq)) break;
      upTo = message.seq;
    }
    // What the page counts as displayed (P6), on the log element itself: the browser cases read it.
    element.dataset.displayedThrough = String(upTo ?? readFrom);
    if (upTo !== null) displayed(upTo);
  };

  useLayoutEffect(() => {
    const element = scroller.current;
    if (element === null) return;
    const previous = before.current;
    const linked = target === null ? null : element.querySelector<HTMLElement>(`[data-seq="${target}"]`);
    if (!previous.positioned && shown.length > 0) {
      // Until the first read is complete (the page around a target, then forward to the head), the view is placed again
      // after every page: messages added below would otherwise push a target out of view.
      if (linked !== null) { linked.scrollIntoView({ block: "center" }); following.current = false; }
      else element.scrollTop = element.scrollHeight;
      previous.positioned = !view.loading;
    } else if (previous.directOnly !== directOnly) {
      if (following.current) element.scrollTop = element.scrollHeight;
    } else if (previous.first !== null && first !== null && first < previous.first) {
      // Older messages arrived above: the first visible message stays where it was.
      element.scrollTop = previous.top + (element.scrollHeight - previous.height);
    } else if (pendingShown.length > previous.pending) {
      // The person sent a message: the view goes to it.
      element.scrollTop = element.scrollHeight;
      following.current = true;
      setScrolledUp(false);
      setFresh(0);
    } else if (last !== null && previous.last !== null && last > previous.last) {
      if (following.current) element.scrollTop = element.scrollHeight;
      else setFresh((count) => count + shown.filter((message) => message.seq > previous.last!).length);
    }
    before.current = { first, last, height: element.scrollHeight, top: element.scrollTop, positioned: previous.positioned, pending: pendingShown.length, directOnly };
    observe();
    // Older pages are read until the view is filled or the start is reached: a view that cannot be scrolled (a short
    // page, or a filter that hides what was read) gets no scroll event to ask for them.
    // Only after a first page: a room whose first read failed has no start to reach yet (head is null).
    if (!view.loading && view.head !== null && !view.startReached && !view.olderLoading && view.olderError === null && element.scrollHeight <= element.clientHeight) loadOlder();
  });

  const onScroll = () => {
    const element = scroller.current;
    if (element === null) return;
    const atBottom = element.scrollHeight - element.scrollTop - element.clientHeight <= BOTTOM_SLACK_PX;
    following.current = atBottom;
    setScrolledUp(!atBottom);
    if (atBottom) setFresh(0);
    observe();
    before.current = { ...before.current, height: element.scrollHeight, top: element.scrollTop };
    // A failed older page is read again only by its Retry.
    if (element.scrollTop <= OLDER_TRIGGER_PX && !view.startReached && !view.olderLoading && view.olderError === null) loadOlder();
  };
  const jump = () => {
    const element = scroller.current;
    if (element === null) return;
    element.scrollTop = element.scrollHeight;
    following.current = true;
    setScrolledUp(false);
    setFresh(0);
  };

  let content: ReactNode;
  if (view.loading && view.messages.length === 0) {
    content = <div className="tl-sk" aria-busy="true"><p className="sr-only" role="status">Loading messages…</p>
      {[1, 2, 3, 4, 5].map((index) => <div key={index} className="msg msg-sk"><span className="skeleton sk-30" /><span className="skeleton" /><span className="skeleton sk-60" /></div>)}</div>;
  } else if (view.head === null) {
    // The first read failed: nothing was read, so nothing of the history is shown; the failure says so above the
    // timeline (its notice, or the connection bar). The person's own messages are shown below all the same.
    content = null;
  } else if (shown.length === 0 && !view.startReached && view.olderError !== null && !view.olderLoading) {
    // Older pages may hold something, but reading them failed: the notice above the timeline says so, with its Retry.
    content = <div className="empty timeline-empty"><UiIcon name="alert" /><p>Nothing to show until older messages can be read.</p></div>;
  } else if (shown.length === 0 && !view.startReached) {
    // Nothing shown yet, but older pages may hold something: they are being read.
    content = <div className="list-foot" role="status"><span className="spinner" aria-hidden="true" />Loading older messages…</div>;
  } else if (shown.length === 0 && pendingShown.length === 0) {
    content = <div className="empty timeline-empty"><UiIcon name="inbox" /><p>{view.messages.length === 0 ? "No messages yet." : "No direct messages in this room."}</p></div>;
  } else {
    const items: ReactNode[] = [];
    if (view.olderLoading) items.push(<div key="older" className="list-foot" role="status"><span className="spinner" aria-hidden="true" />Loading older messages…</div>);
    else if (view.startReached && retentionDays !== null) items.push(<div key="start" className="list-foot list-end retention-start">Start of the history kept by retention: this room keeps messages for {retentionDays} days</div>);
    let day: string | null = null;
    for (const message of shown) {
      const today = localDay(message.createdAt);
      if (today !== day) { items.push(<div key={`day-${message.seq}`} className="day-sep" role="separator">{dayLabel(message.createdAt)}</div>); day = today; }
      items.push(<Item key={message.seq} message={message} room={room} names={names} others={view.others.has(message.seq)} target={target === message.seq} actions={actions} />);
    }
    content = items;
  }
  // U16-08: the person's messages and their controls whatever the state of the history read.
  const own = pendingShown.map((entry) => <PendingMessage key={entry.requestId} pending={entry} room={room} names={names} actions={pendingActions} />);
  return <div className="timeline" role="log" aria-label={`Messages in ${room}`} aria-live={scrolledUp ? "off" : "polite"} tabIndex={0} ref={scroller} onScroll={onScroll}>
    <div className="timeline-inner">{content}{own}</div>
    {fresh > 0 && <div className="pill-sticky"><button type="button" className="pill-btn" onClick={jump}><UiIcon name="arrow-down" small />{fresh} new {fresh === 1 ? "message" : "messages"}</button></div>}
  </div>;
}

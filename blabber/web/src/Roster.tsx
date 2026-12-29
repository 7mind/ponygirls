import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import type { Participant } from "@ponygirls/blabber-api/blabber/api/Participant.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { UiIcon } from "./Masthead.tsx";
import { CopyButton } from "./MessageBody.tsx";
import { ACTIVITY_WORDS, localClock, personHandle, presenceWords } from "./words.ts";
import { bindOutsideDismiss } from "ui-web/overlay-menu.js";
import { focusMenu, menuKeys, useOverlay } from "./overlay.ts";
import type { Readable } from "./workspace.ts";
import type { RoomInfo } from "@ponygirls/blabber-api/blabber/api/RoomInfo.js";
import { RetryButton } from "./Retry.tsx";

/** The session id is shown by its last characters; their leading characters are shared between sessions (Q196). */
const SESSION_TAIL = 8;
const POPOVER_GAP_PX = 8;
const NARROW = "(max-width: 720px)";

function KindChip({ participant }: { participant: Participant }) {
  return participant.kind === ParticipantKind.Human
    ? <span className="chip chip-person">person</span>
    : <span className="chip chip-outline chip-harness">{participant.agent?.harness ?? "agent"}</span>;
}

function Reported({ value }: { value: string }) {
  return value === "" ? <span className="muted">not reported</span> : <>{value}</>;
}

/** The identification popover (9.7, 7b, 7i): what the session reports, marked as not verified. */
function Identification({ participant, anchor, close, message, remove }: { participant: Participant; anchor: HTMLElement; close(): void; message: (() => void) | null; remove: (() => void) | null }) {
  const popover = useRef<HTMLElement>(null);
  const agent = participant.agent;
  useLayoutEffect(() => {
    const position = () => {
      const element = popover.current;
      if (element === null) return;
      // Wide: fixed beside the roster, so that its scroller does not clip it (through the CSSOM: no inline style
      // attribute under the page's policy). Narrow: an expanded row (CSS).
      if (window.matchMedia(NARROW).matches) { element.style.removeProperty("left"); element.style.removeProperty("top"); return; }
      const rowEl = anchor.closest(".roster-row");
      if (rowEl === null) return;
      const row = rowEl.getBoundingClientRect();
      const top = Math.max(POPOVER_GAP_PX, Math.min(row.top, window.innerHeight - element.offsetHeight - POPOVER_GAP_PX));
      element.style.setProperty("left", `${Math.max(POPOVER_GAP_PX, row.left - element.offsetWidth - POPOVER_GAP_PX)}px`);
      element.style.setProperty("top", `${top}px`);
    };
    position();
    const scroller = anchor.closest(".roster-body");
    window.addEventListener("resize", position);
    scroller?.addEventListener("scroll", position, { passive: true });
    return () => {
      window.removeEventListener("resize", position);
      scroller?.removeEventListener("scroll", position);
    };
  }, [anchor]);
  useEffect(() => {
    return bindOutsideDismiss([anchor, popover.current], () => close());
  }, [anchor, close]);
  if (agent === undefined) return null;
  const held = participant.activity === Activity.IdleHeld;
  return <section className="popover ident-pop" role="dialog" aria-label={`Identification of ${participant.handle}`} ref={popover}>
    <div className="ident-head"><strong className="h-handle">{participant.handle}</strong> <KindChip participant={participant} /></div>
    <dl className="dl dl-fixed small">
      <dt>State</dt><dd>{presenceWords(participant)}{participant.presence !== Presence.Left && <> · <span className={held ? "ident-held" : undefined}>{ACTIVITY_WORDS[participant.activity]}</span></>}</dd>
      <dt>OS user, host</dt><dd>{agent.username === "" ? <span className="muted">not reported</span> : agent.username}@{agent.hostname === "" ? <span className="muted">host not reported</span> : agent.hostname}</dd>
      <dt>Model</dt><dd><Reported value={agent.model} /></dd>
      <dt>Effort</dt><dd><Reported value={agent.effort} /></dd>
      <dt>Session</dt><dd className="row"><code>…{agent.sessionId.slice(-SESSION_TAIL)}</code><CopyButton text={agent.sessionId} label={`Copy the whole session id ${agent.sessionId}`} done="Session id copied" icon="copy" /></dd>
      <dt>Accepts</dt><dd>{participant.accept === Accept.Own ? "messages of its own account only" : "messages of every room member"}</dd>
    </dl>
    <p className="ident-note"><UiIcon name="info" small />Reported by the session; not verified by the server.</p>
    {(message !== null || remove !== null) && <div className="row">
      {message !== null && <button type="button" className="btn btn-sm" onClick={() => { message(); close(); }}><UiIcon name="mail" small />Message directly</button>}
      {remove !== null && <button type="button" className="btn btn-sm btn-danger-quiet" onClick={() => { close(); remove(); }}>Remove…</button>}</div>}
  </section>;
}

/** A participant's actions (the mockup's row menu): "Message directly" fills the composer's recipients (9.7); "Remove…"
 * opens the remove dialog (7d). */
function RowMenu({ handle, message, remove }: { handle: string; message: (() => void) | null; remove: (() => void) | null }) {
  const overlay = useOverlay();
  const menu = useRef<HTMLDivElement>(null);
  useEffect(() => { if (overlay.open) focusMenu(menu.current); }, [overlay.open]);
  return <div className="anchor" ref={overlay.anchor}>
    <button type="button" ref={overlay.trigger} className="btn btn-ghost btn-sm btn-icon" aria-label={`Actions for ${handle}`} aria-haspopup="menu" aria-expanded={overlay.open} onClick={overlay.toggle}><UiIcon name="more" /></button>
    {overlay.open && <div className="menu" role="menu" aria-label={`Actions for ${handle}`} ref={menu} onKeyDown={menuKeys}>
      {message !== null && <button type="button" className="menu-item" role="menuitem" tabIndex={-1} onClick={() => { overlay.close(false); message(); }}><UiIcon name="mail" />Message directly</button>}
      {remove !== null && <button type="button" className="menu-item is-danger" role="menuitem" tabIndex={-1} onClick={() => { overlay.close(true); remove(); }}><UiIcon name="trash" />Remove…</button>}
    </div>}
  </div>;
}

function Row({ participant, account, open, toggle, message, remove }: { participant: Participant; account: string; open: boolean; toggle(anchor: HTMLElement | null): void;
  message: ((handle: string) => void) | null; remove: (() => void) | null }) {
  const trigger = useRef<HTMLButtonElement>(null);
  const you = participant.handle === personHandle(account);
  const agent = participant.kind === ParticipantKind.Agent;
  const left = participant.presence === Presence.Left;
  const status = participant.presence === Presence.Online ? "status-ok" : left ? "status-idle status-left" : "status-idle";
  const held = participant.activity === Activity.IdleHeld;
  const direct = message === null || left || you ? null : () => message(participant.handle);
  return <li className={open ? "roster-row is-open" : "roster-row"}>
    <div className="r-main">
      <div className="r-line1">
        <span className="h-handle">{participant.handle}</span>{participant.kind === ParticipantKind.Human && participant.displayName !== "" && <span className="h-dname">{participant.displayName}</span>}
        {you && <span className="h-you">(you)</span>}
        <KindChip participant={participant} />
        {agent && participant.owner === account && !left && <span className="chip chip-yours" title="An agent session of your account: it treats your messages as coming from you">yours</span>}
        {agent && participant.accept === Accept.Own && <span className="chip chip-outline" title="Accepts messages of its own account only">own account only</span>}
      </div>
      <div className="r-line2"><span className={`status ${status}`}>{presenceWords(participant)}</span>
        {agent && !left && <><span className="sep" />{held
          ? <span className="r-activity is-attention"><UiIcon name="alert" small />{ACTIVITY_WORDS[participant.activity]}</span>
          : <span className="r-activity">{ACTIVITY_WORDS[participant.activity]}</span>}</>}
      </div>
      {participant.about !== "" && <div className="r-about">{participant.about}</div>}
    </div>
    {(agent || direct !== null || remove !== null) && <div className="r-actions">{agent && <div className="anchor">
      <button type="button" ref={trigger} className="btn btn-ghost btn-sm" aria-haspopup="dialog" aria-expanded={open} onClick={() => toggle(trigger.current)}>
        <UiIcon name="info" small /><span className="sr-only">Identification of {participant.handle}</span>
      </button>
      {open && trigger.current !== null && <Identification participant={participant} anchor={trigger.current} close={() => { toggle(null); trigger.current?.focus(); }} message={direct} remove={remove} />}
    </div>}
    {(direct !== null || remove !== null) && <RowMenu handle={participant.handle} message={direct} remove={remove} />}</div>}
  </li>;
}

export interface RosterProps {
  roster: Readable<{ room: RoomInfo; participants: readonly Participant[] }>;
  account: string;
  /** The page is offline: the list is marked possibly out of date. */
  stale: boolean;
  now: () => number;
  retry(): void;
  close(): void;
  /** "Message directly": adds the handle to the composer's recipients; `null` while the person may not post. */
  message: ((handle: string) => void) | null;
  /** "Remove…" of a participant (7d): what opens its dialog, or `null` where the person is offered none (one that left,
   * the person, another account's participant to an account that is no administrator). */
  remove(participant: Participant): (() => void) | null;
}

/** The roster (9.7): people, agents, then those who left (collapsed), with the states of 7e to 7h. */
export function Roster({ roster, account, stale, now, retry, close, message, remove }: RosterProps) {
  const [open, setOpen] = useState<string | null>(null);
  const participants = roster.value?.participants ?? [];
  const active = participants.filter((participant) => participant.presence !== Presence.Left);
  const people = active.filter((participant) => participant.kind === ParticipantKind.Human);
  const agents = active.filter((participant) => participant.kind === ParticipantKind.Agent);
  const left = participants.filter((participant) => participant.presence === Presence.Left);
  const row = (participant: Participant) => <Row key={participant.handle} participant={participant} account={account} open={open === participant.handle}
    toggle={(anchor) => setOpen(anchor === null || open === participant.handle ? null : participant.handle)} message={message} remove={remove(participant)} />;
  let body;
  if (roster.value === null && roster.error === null) {
    body = <div className="roster-sk" aria-busy="true"><span className="sr-only">Loading the roster…</span>
      {[1, 2, 3, 4, 5].map((index) => <div key={index} className="roster-sk-row"><span className="skeleton sk-60" /><span className="skeleton sk-30" /></div>)}</div>;
  } else {
    body = <>
      {roster.error !== null && <div className="notice notice-danger roster-notice" role="alert"><UiIcon name="alert" /><div className="grow">
        <div className="notice-title">The roster could not be read</div>{roster.readAt !== null && <>The list below is from {localClock(roster.readAt)}.</>}
        <div className="notice-actions"><RetryButton retryAt={roster.error.retryAt} now={now} onClick={retry} /></div></div></div>}
      {stale && roster.error === null && roster.readAt !== null && <p className="stale-mark" role="status"><UiIcon name="clock" small />Possibly out of date: last read {localClock(roster.readAt)}</p>}
      {roster.value !== null && (active.length === 0
        // 7e: nobody active (an administrator reading a room whose participants have all left).
        ? <div className="empty roster-empty"><UiIcon name="users" /><p>Nobody here yet.</p></div>
        : <>
          <section aria-labelledby="r-people"><h3 className="eyebrow roster-group" id="r-people">People · {people.length}</h3><ul className="roster-list">{people.map(row)}</ul></section>
          <section aria-labelledby="r-agents"><h3 className="eyebrow roster-group" id="r-agents">Agents · {agents.length}</h3><ul className="roster-list">{agents.map(row)}</ul></section>
        </>)}
      {roster.value !== null && left.length > 0 && <details className="roster-left"><summary className="eyebrow roster-group"><UiIcon name="chevron-right" small />Left · {left.length}</summary><ul className="roster-list">{left.map(row)}</ul></details>}
    </>;
  }
  return <aside className="room-roster" id="room-roster" aria-label="Roster">
    <header className="roster-head"><h2>Roster</h2><span className="muted small">{active.length} active</span>
      <button type="button" className="btn btn-ghost btn-icon btn-sm" aria-label="Close roster" onClick={close}><UiIcon name="x" /></button></header>
    <div className="roster-body">{body}</div>
  </aside>;
}

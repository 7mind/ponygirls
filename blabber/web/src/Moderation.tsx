/**
 * The administrator's part of a room page and moderation (U17; design 9.10, rules 9.21 P1, 9.22; views 4b, 4c, 4e to 4j,
 * 7d, 8a, 8c): the banner "Reading as administrator" with the switch "Show direct messages of others", the line of P10,
 * and the dialogs of the moderation acts. A dialog holds the act it was opened for (`ModerationAct`, frozen at opening):
 * its room and participant never come from what is rendered later, so no re-render, list refresh or room change makes it
 * act on another target. Handles, room ids and failure texts are plain text.
 */
import { useEffect, useId, useLayoutEffect, useRef, useState, type ReactNode } from "react";
import { UiIcon } from "./Masthead.tsx";
import type { MutationOutcome } from "./participation.ts";
import { noAnswerWords, refusalMessage } from "./words.ts";

/** The words of the switch (4b, 4c) and of its menu entry (4e, N36). */
export const OTHERS_SWITCH = "Show direct messages of others";

/** One moderation act, as the person chose it: who and where are fixed when the dialog opens. `agent`: the participant
 * is an agent session (else a person). `admin`: the act needs the administrator's role (archive, unarchive, removing
 * another account's participant); an act on the account's own participants does not. */
export type ModerationAct =
  | { readonly kind: "remove"; readonly room: string; readonly handle: string; readonly agent: boolean; readonly admin: boolean }
  | { readonly kind: "archive" | "unarchive"; readonly room: string; readonly admin: true };

/** The switch of a banner: a checkbox with the switch's look (shared `.switch`). */
function OthersSwitch({ on, toggle }: { on: boolean; toggle(): void }) {
  return <label className="switch"><input type="checkbox" checked={on} onChange={toggle} />{OTHERS_SWITCH}</label>;
}

/**
 * "Reading as administrator" (rule 9.22.4): always in a room of which the account is no member (4b, 4c, with Join…);
 * in a member room only while the switch is on (4f, 4i, 4j); none in a member room while it is off (4e).
 */
export function AdminBanner({ member, on, toggle, join }: { member: boolean; on: boolean; toggle(): void; join: (() => void) | null }) {
  if (member && !on) return null;
  return <div className="admin-banner" role="status" data-admin-banner=""><UiIcon name="shield" />
    <span className="grow"><strong>Reading as administrator.</strong>{member ? "" : " You are not a member of this room."}
      {on && <> <strong>Direct messages of others are shown</strong> and marked "not addressed to you".</>}</span>
    <OthersSwitch on={on} toggle={toggle} />
    {!member && join !== null && <button type="button" className="btn btn-sm" onClick={join}>Join…</button>}
  </div>;
}

/** P10: the service refused the switch while the role stayed (words of U17; no view of the mockup has them). */
export const SWITCH_REFUSED = "This server does not allow reading direct messages between other accounts; the switch is off.";
export function SwitchRefused({ dismiss }: { dismiss(): void }) {
  return <div className="room-notice"><div className="notice notice-warn" role="status" data-switch-refused=""><UiIcon name="shield" />
    <div className="grow">{SWITCH_REFUSED}</div>
    <button type="button" className="btn btn-ghost btn-sm btn-icon" aria-label="Dismiss" onClick={dismiss}><UiIcon name="x" /></button></div></div>;
}

/** The words of a dialog (the build brief, section 7, "Dialogs"; a person's removal is U17's, the mockup words only an
 * agent session's). */
function dialogWords(act: ModerationAct): { title: string; body: ReactNode; confirm: string; danger: boolean } {
  switch (act.kind) {
    case "remove": return act.agent
      ? { title: `Remove ${act.handle}?`, danger: true, confirm: "Remove",
        body: <><p><strong>{act.handle}</strong> is removed from <strong>{act.room}</strong>. The session stops receiving messages from this room; its polling ends with a notice in its terminal.</p>
          <p>Its messages stay. The session can enable Blabber again.</p></> }
      : { title: `Remove ${act.handle}?`, danger: true, confirm: "Remove",
        body: <><p><strong>{act.handle}</strong> is removed from <strong>{act.room}</strong>. The person is no longer joined there and can join again.</p>
          <p>The messages stay.</p></> };
    case "archive": return { title: `Archive ${act.room}?`, danger: true, confirm: "Archive room",
      body: <><p>Every session and person in the room is detached at once. <strong>Nothing is deleted</strong>: members keep reading the history and the roster.</p>
        <p>While it is archived, nobody can join, attach or post. You can unarchive it later; nobody is attached again by that.</p></> };
    case "unarchive": return { title: `Unarchive ${act.room}?`, danger: false, confirm: "Unarchive room",
      body: <><p>The room admits joins, attaches and new posts again. A system line records it.</p>
        <p>Nobody is attached again: sessions enable Blabber and people join again themselves.</p></> };
  }
}

/**
 * The dialog of one moderation act (7d, 8a, 8c): a modal `<dialog>` that keeps the focus inside and returns it to the
 * control that opened it. Confirming sends `act` once; its outcome settles it: done or aborted (its actor or its room
 * ended) closes the dialog, a refusal (classified by `Failure.code` and `Failure.reason`; the server's message shown) or
 * no answer stays in it, and confirming again is the person's explicit new act.
 */
export function ModerationDialog({ act, run, close, now }: { act: ModerationAct; run(act: ModerationAct): Promise<MutationOutcome>; close(): void; now: () => number }) {
  const dialog = useRef<HTMLDialogElement>(null);
  const titleId = useId();
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const mounted = useRef(false);
  useEffect(() => { mounted.current = true; return () => { mounted.current = false; }; }, []);
  useLayoutEffect(() => {
    const element = dialog.current;
    if (element === null) return;
    const opener = document.activeElement;
    element.showModal();
    return () => { element.close(); if (opener instanceof HTMLElement && opener.isConnected) opener.focus(); };
  }, []);
  const confirm = async () => {
    setPending(true);
    setError(null);
    const outcome = await run(act);
    if (!mounted.current) return;
    setPending(false);
    if (outcome.kind === "done" || outcome.kind === "aborted") close();
    else setError(outcome.kind === "refused" ? refusalMessage(outcome.refusal, now()) : noAnswerWords(outcome.invalid));
  };
  const words = dialogWords(act);
  return <dialog className="dialog" ref={dialog} aria-labelledby={titleId} data-act={act.kind} onCancel={(event) => { event.preventDefault(); close(); }}>
    <div className="dialog-head"><h2 id={titleId}>{words.title}</h2>
      <button type="button" className="btn btn-ghost btn-icon btn-sm" aria-label="Close" onClick={close}><UiIcon name="x" /></button></div>
    <div className="dialog-body">{words.body}
      {error !== null && <div className="field-error" role="alert"><UiIcon name="alert" small />{error}</div>}</div>
    <div className="dialog-foot"><button type="button" className="btn" onClick={close}>Cancel</button>
      <button type="button" className={words.danger ? "btn btn-danger" : "btn btn-primary"} disabled={pending} onClick={() => void confirm()}>{words.confirm}</button></div>
  </dialog>;
}

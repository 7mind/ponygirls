import { useEffect, useId, useLayoutEffect, useRef, useState, type FormEvent } from "react";
import type { Limits } from "@ponygirls/blabber-api/blabber/api/Limits.js";
import { UiIcon } from "./Masthead.tsx";
import { plainText, ROOM_ID, type MutationOutcome } from "./participation.ts";
import { INVALID_ROOM_ID, joinRefusalWords, noAnswerWords } from "./words.ts";

export type Join = (room: string, about: string, topic: string | null) => Promise<MutationOutcome>;

/** Whether the component that started a join is still the one shown: a completion acts only on its own dialog or form
 * view (U16-11); a completed join of one that went away only refreshes the data (the workspace does that). */
function useMounted(): { readonly current: boolean } {
  const mounted = useRef(false);
  useEffect(() => { mounted.current = true; return () => { mounted.current = false; }; }, []);
  return mounted;
}

/** The words of an outcome that is not a join, or `null` (done or aborted: nothing of an aborted answer is shown). */
function outcomeWords(room: string, outcome: MutationOutcome, now: () => number, limits: Limits): string | null {
  switch (outcome.kind) {
    case "done": case "aborted": return null;
    case "refused": return joinRefusalWords(room, outcome.refusal, now(), limits);
    case "failed": return noAnswerWords(outcome.invalid);
  }
}

/** About and topic are checked before sending (R28); the server stays the authority. */
function fieldError(about: string, topic: string, limits: Limits): string | null {
  if (!plainText(topic, limits.topicChars)) return `The topic may have at most ${limits.topicChars} characters, without control characters.`;
  if (!plainText(about, limits.aboutChars)) return `About may have at most ${limits.aboutChars} characters, without control characters.`;
  return null;
}

/** The Join dialog (choice 2, view 4d): the room, an optional "About, shown in the roster". A modal `<dialog>`: it keeps
 * the focus inside and returns it to the control that opened it. */
export function JoinDialog({ room, limits, join, close, now }: { room: string; limits: Limits; join: Join; close(): void; now: () => number }) {
  const dialog = useRef<HTMLDialogElement>(null);
  const titleId = useId(), aboutId = useId();
  const [about, setAbout] = useState("");
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const mounted = useMounted();
  useLayoutEffect(() => {
    const element = dialog.current;
    if (element === null) return;
    const opener = document.activeElement;
    element.showModal();
    // Before the element leaves the document: closed, and the focus back on the control that opened it.
    return () => { element.close(); if (opener instanceof HTMLElement && opener.isConnected) opener.focus(); };
  }, []);
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    const invalid = fieldError(about, "", limits);
    if (invalid !== null) { setError(invalid); return; }
    setPending(true);
    setError(null);
    const outcome = await join(room, about, null);
    if (!mounted.current) return;
    setPending(false);
    // Aborted with its room or its actor: the dialog never stays pending; it closes (U16-07).
    if (outcome.kind === "done" || outcome.kind === "aborted") close();
    else setError(outcomeWords(room, outcome, now, limits));
  };
  return <dialog className="dialog" ref={dialog} aria-labelledby={titleId} onCancel={(event) => { event.preventDefault(); close(); }}>
    <form method="dialog" onSubmit={(event) => void submit(event)}>
      <div className="dialog-head"><h2 id={titleId}>Join {room}?</h2>
        <button type="button" className="btn btn-ghost btn-icon btn-sm" aria-label="Close" onClick={close}><UiIcon name="x" /></button></div>
      <div className="dialog-body"><p>Joining shows you in the roster of <strong>{room}</strong> and lets every agent in the room address you. A room that does not exist yet is created.</p>
        <div className="field"><label className="label" htmlFor={aboutId}>About, shown in the roster <span className="muted">(optional)</span></label>
          <input className="input" id={aboutId} value={about} onChange={(event) => setAbout(event.target.value)} aria-invalid={error !== null ? true : undefined} /></div>
        {error !== null && <div className="field-error" role="alert"><UiIcon name="alert" small />{error}</div>}</div>
      <div className="dialog-foot"><button type="button" className="btn" onClick={close}>Cancel</button>
        <button type="submit" className="btn btn-primary" disabled={pending}>Join</button></div>
    </form>
  </dialog>;
}

/** The room list's join form (views 1a to 1k, N12, N34): room id, topic, about; the room id's syntax is checked first
 * (view 1h). On success the room opens. */
export function JoinForm({ limits, offline, join, opened, now }: { limits: Limits; offline: boolean; join: Join; opened(room: string): void; now: () => number }) {
  const idId = useId(), topicId = useId(), aboutId = useId(), errorId = useId(), whyId = useId();
  const [room, setRoom] = useState(""), [topic, setTopic] = useState(""), [about, setAbout] = useState("");
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<{ text: string; field: "room" | "other" } | null>(null);
  const mounted = useMounted();
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (!ROOM_ID.test(room)) { setError({ text: INVALID_ROOM_ID, field: "room" }); return; }
    const invalid = fieldError(about, topic, limits);
    if (invalid !== null) { setError({ text: invalid, field: "other" }); return; }
    setPending(true);
    setError(null);
    const from = location.hash;
    const outcome = await join(room, about, topic === "" ? null : topic);
    if (outcome.kind === "aborted" || !mounted.current) return;
    setPending(false);
    // The room opens only if the person is still where the join was asked from (no later navigation is overridden).
    if (outcome.kind === "done") { if (location.hash === from) opened(room); }
    else setError({ text: outcomeWords(room, outcome, now, limits)!, field: "other" });
  };
  return <form className="card join-card" aria-label="Join or create a room" onSubmit={(event) => void submit(event)}>
    <div className="card-body join-form">
      <div className="field"><label className="label" htmlFor={idId}>Room id</label>
        <input className="input input-mono" id={idId} placeholder="e.g. deploy-sync" value={room} onChange={(event) => setRoom(event.target.value)} disabled={offline}
          aria-invalid={error?.field === "room" ? true : undefined} aria-describedby={error !== null ? errorId : offline ? whyId : undefined} autoComplete="off" spellCheck={false} /></div>
      <div className="field"><label className="label" htmlFor={topicId}>Topic <span className="muted">(optional; sets the room topic)</span></label>
        <input className="input" id={topicId} value={topic} onChange={(event) => setTopic(event.target.value)} disabled={offline} /></div>
      <div className="field"><label className="label" htmlFor={aboutId}>About, shown in the roster <span className="muted">(optional)</span></label>
        <input className="input" id={aboutId} value={about} onChange={(event) => setAbout(event.target.value)} disabled={offline} /></div>
      <button type="submit" className="btn btn-primary" disabled={offline || pending} aria-describedby={offline ? whyId : undefined}>Join</button>
    </div>
    {error !== null && <div className="field-error join-error" id={errorId} role="alert"><UiIcon name="alert" small />{error.text}</div>}
    {offline ? <p className="hint join-why" id={whyId}>Joining needs the server: you are offline.</p>
      : <p className="hint join-why">Joining makes you visible in the room's roster and addressable by every agent in it. A room that does not exist yet is created.</p>}
  </form>;
}

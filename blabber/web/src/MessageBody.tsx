import { useEffect, useState } from "react";
import { inlineParts, messageBlocks, textBlocks } from "./format.ts";
import { UiIcon } from "./Masthead.tsx";

const COPIED_FEEDBACK_MS = 2000;

/** Copies `text` to the clipboard, with a status for screen readers; adapted from Chronicle's transcript. */
/** `text`: what is copied, or a function that makes it when the button is pressed (an address of the page). */
export function CopyButton({ text, label, done, icon }: { text: string | (() => string); label: string; done: string; icon: "copy" | "link" }) {
  const [copied, setCopied] = useState(false), [error, setError] = useState<string | null>(null);
  useEffect(() => {
    if (!copied) return;
    const timer = window.setTimeout(() => setCopied(false), COPIED_FEEDBACK_MS);
    return () => window.clearTimeout(timer);
  }, [copied]);
  async function copy() {
    setCopied(false);
    try { await navigator.clipboard.writeText(typeof text === "string" ? text : text()); setCopied(true); setError(null); }
    catch { setError("Clipboard unavailable. Select and copy the text manually."); }
  }
  return <span className="copy-action">
    <button type="button" className="btn btn-ghost btn-sm btn-icon" aria-label={label} title={label} onClick={() => void copy()}><UiIcon name={copied ? "check" : icon} small /></button>
    <span className="sr-only" role="status">{copied ? done : ""}</span>
    {error !== null && <span className="field-error" role="alert">{error}</span>}
  </span>;
}

function Inline({ text }: { text: string }) {
  return <>{inlineParts(text).map((part, index) => {
    switch (part.kind) {
      case "code": return <code key={index}>{part.text}</code>;
      case "strong": return <strong key={index}>{part.text}</strong>;
      case "emphasis": return <em key={index}>{part.text}</em>;
      case "link": return part.bare
        ? <a key={index} href={part.href} rel="noopener noreferrer nofollow" target="_blank">{part.text}</a>
        : <span key={index}><a href={part.href} rel="noopener noreferrer nofollow" target="_blank">{part.text}</a> <span className="link-addr">({part.href.replace(/^https?:\/\//, "")})</span></span>;
      case "text": return <span key={index}>{part.text}</span>;
    }
  })}</>;
}

function Lines({ lines }: { lines: readonly string[] }) {
  return <>{lines.map((line, index) => <span key={index}>{index > 0 && <br />}<Inline text={line} /></span>)}</>;
}

/** A message body in the safe Markdown subset (choice 9): no HTML, no images; links show their address. */
export function MessageBody({ text }: { text: string }) {
  return <div className="message-formatted-text">{messageBlocks(text).flatMap((block, index) => block.kind === "code"
    ? [<div className="message-code" key={index}>
        <div className="message-code-bar"><span>{block.language === "" ? "code" : block.language}</span><CopyButton text={block.text} label="Copy code" done="Code copied" icon="copy" /></div>
        <pre><code>{block.text}</code></pre>
      </div>]
    : textBlocks(block.text).map((inner, inside) => inner.kind === "paragraph"
      ? <p key={`${index}.${inside}`}><Lines lines={inner.lines} /></p>
      : inner.ordered
        ? <ol key={`${index}.${inside}`} start={inner.start}>{inner.items.map((item, at) => <li key={at}><Inline text={item} /></li>)}</ol>
        : <ul key={`${index}.${inside}`}>{inner.items.map((item, at) => <li key={at}><Inline text={item} /></li>)}</ul>))}
  </div>;
}

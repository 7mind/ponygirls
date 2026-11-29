import { useEffect, useState } from "react";
import { UiIcon } from "./Masthead.tsx";

const SECOND_MS = 1000;

/** Retry of a failed read. While the server's `Retry-After` of a `rate-limited` or `unavailable` refusal runs, it is disabled and shows
 * the wait; the workspace does not send the route before then either. */
export function RetryButton({ retryAt, now, onClick }: { retryAt: number | null; now: () => number; onClick(): void }) {
  const [, tick] = useState(0);
  const waiting = retryAt !== null && now() < retryAt;
  useEffect(() => {
    if (!waiting) return;
    const timer = window.setInterval(() => tick((value) => value + 1), SECOND_MS);
    return () => window.clearInterval(timer);
  }, [waiting, retryAt]);
  const seconds = retryAt === null ? 0 : Math.ceil((retryAt - now()) / SECOND_MS);
  return <button type="button" className="btn btn-sm" disabled={waiting} onClick={onClick}><UiIcon name="refresh" />{waiting ? `Retry in ${seconds} s` : "Retry"}</button>;
}

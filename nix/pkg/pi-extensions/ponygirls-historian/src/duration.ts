const SECOND_MS = 1000;
const MINUTE_S = 60;
const HOUR_S = 3600;

/** The time left until an instant, rounded up to whole seconds: `8s`, `2m14s`, `10m`, `1h05m`. */
export function formatDuration(ms: number): string {
  const seconds = Math.max(0, Math.ceil(ms / SECOND_MS));
  if (seconds < MINUTE_S) return `${seconds}s`;
  const padded = (value: number): string => value === 0 ? '' : String(value).padStart(2, '0');
  if (seconds < HOUR_S) { const rest = padded(seconds % MINUTE_S); return `${Math.floor(seconds / MINUTE_S)}m${rest === '' ? '' : `${rest}s`}`; }
  const minutes = padded(Math.floor((seconds % HOUR_S) / MINUTE_S));
  return `${Math.floor(seconds / HOUR_S)}h${minutes === '' ? '' : `${minutes}m`}`;
}

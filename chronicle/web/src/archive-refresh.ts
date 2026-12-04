/** The shortest wait between the end of a read of the Archive view and its next periodic read. */
export const ARCHIVE_REFRESH_MS = 20_000;
/**
 * The wait is at least this multiple of the time the read took: the periodic reads of one view then occupy the server at
 * most about a tenth of the time, whatever a read costs.
 */
export const ARCHIVE_REFRESH_READ_MULTIPLE = 9;
/** The wait from the end of a read of the view (all its loaded pages; `readMs` from its start to its end) to its next periodic read. */
export function archiveRefreshWait(readMs: number): number {
  if (!Number.isFinite(readMs) || readMs < 0) throw new Error('Invalid Archive read duration.');
  return Math.max(ARCHIVE_REFRESH_MS, ARCHIVE_REFRESH_READ_MULTIPLE * readMs);
}

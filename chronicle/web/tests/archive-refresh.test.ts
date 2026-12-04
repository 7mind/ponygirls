import test from 'node:test';
import assert from 'node:assert/strict';
import { ARCHIVE_REFRESH_MS, ARCHIVE_REFRESH_READ_MULTIPLE, archiveRefreshWait } from '../src/archive-refresh.ts';

test('BA specified: the Archive view refreshes 20 seconds after a read at the earliest, and waits nine times the read\'s duration', () => {
  assert.equal(ARCHIVE_REFRESH_MS, 20_000); assert.equal(ARCHIVE_REFRESH_READ_MULTIPLE, 9);
});
test('BA specified: a fast read is followed by the next periodic read after the refresh interval', () => {
  for (const readMs of [0, 300, 2_222]) assert.equal(archiveRefreshWait(readMs), ARCHIVE_REFRESH_MS, `${readMs} ms`);
});
test('BA specified: a slow read is followed by the next periodic read after nine times its duration', () => {
  assert.equal(archiveRefreshWait(2_223), 20_007); assert.equal(archiveRefreshWait(9_000), 81_000); assert.equal(archiveRefreshWait(20_000), 180_000);
});
test('BA specified: a duration that no read can have is rejected, not turned into a wait', () => {
  for (const readMs of [-1, Number.NaN, Number.POSITIVE_INFINITY]) assert.throws(() => archiveRefreshWait(readMs), /Invalid Archive read duration/, `${readMs}`);
});

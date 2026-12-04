/**
 * A journal behind the part of pi's session manager a reader uses: every `getEntries` is a counted copy, the header
 * is one object for as long as the journal is the same one, and the count is the number of entries. `visited` names
 * the entries whose type was read since the last `forget`.
 */
export function countedJournal(sessionId) {
  let raw = [], presented = [], header = {}, copies = 0, serial = 0, visited = [];
  const present = stored => new Proxy(stored, { get(target, key) { if (key === 'type') visited.push(target.id); return target[key]; } });
  const append = entry => {
    const stored = { id: `entry-${serial++}`, parentId: null, timestamp: '2026-12-04T00:00:00.000Z', ...entry };
    raw.push(stored); presented.push(present(stored));
    return stored.id;
  };
  return {
    source: { getSessionId: () => sessionId, getHeader: () => header, getEntryCount: () => raw.length, getEntries: () => { copies++; return [...presented]; } },
    append,
    message: text => append({ type: 'message', message: { role: 'user', content: text, timestamp: 1 } }),
    record: (customType, data) => append({ type: 'custom', customType, data }),
    setting: (customType, data) => append({ type: 'custom', customType, data: { version: 1, sessionId, ...data } }),
    /** Another session takes the place of this one: nothing of the journal read before remains. */
    replace(nextSessionId) { sessionId = nextSessionId; raw = []; presented = []; header = {}; },
    /** The session is loaded again under the same ids: other entry objects, the first `length` of them, each as `rewrite` returns it. */
    reload(length, rewrite) { raw = raw.slice(0, length).map(entry => rewrite({ ...entry })); presented = raw.map(present); header = {}; },
    /** The journal as it stands, for a scan that is not counted; `presented` holds the objects `getEntries` returns. */
    entries: () => raw, presented: () => presented,
    copies: () => copies, visited: () => [...new Set(visited)], forget() { visited = []; },
    sessionId: () => sessionId, length: () => raw.length,
  };
}

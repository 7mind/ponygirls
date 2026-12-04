/**
 * A journal behind the part of pi's session manager a reader uses: every `getEntries` is a counted copy and the leaf
 * is the newest entry. `visited` names the entries whose type was read since the last `forget`.
 */
export function countedJournal(sessionId) {
  let raw = [], presented = [], copies = 0, serial = 0, visited = [];
  const append = entry => {
    const stored = { id: `entry-${serial++}`, parentId: null, timestamp: '2026-12-04T00:00:00.000Z', ...entry };
    raw.push(stored);
    presented.push(new Proxy(stored, { get(target, key) { if (key === 'type') visited.push(target.id); return target[key]; } }));
    return stored.id;
  };
  return {
    source: { getSessionId: () => sessionId, getLeafId: () => raw.length === 0 ? null : raw[raw.length - 1].id, getEntries: () => { copies++; return [...presented]; } },
    append,
    message: text => append({ type: 'message', message: { role: 'user', content: text, timestamp: 1 } }),
    record: (customType, data) => append({ type: 'custom', customType, data }),
    setting: (customType, data) => append({ type: 'custom', customType, data: { version: 1, sessionId, ...data } }),
    /** Another session takes the place of this one: nothing of the journal read before remains. */
    replace(nextSessionId) { sessionId = nextSessionId; raw = []; presented = []; },
    truncate(length) { raw.length = length; presented.length = length; },
    /** The journal as it stands, for a scan that is not counted. */
    entries: () => raw,
    copies: () => copies, visited: () => [...new Set(visited)], forget() { visited = []; },
    sessionId: () => sessionId, length: () => raw.length,
  };
}

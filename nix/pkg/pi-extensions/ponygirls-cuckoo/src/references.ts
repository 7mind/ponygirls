import { getAgentDir } from '@earendil-works/pi-coding-agent';
import { isUuid, profileIds, sessionIds, type IdKind, type ModelIds } from '../../model-ids.ts';

// A task is itself a memory record. Imported records must never be addresses in the local journal.
export function references(session: string) {
  const directory = getAgentDir();
  const sessions = sessionIds(directory);
  const local = profileIds(directory, session);
  const packet = (id: string) => profileIds(directory, JSON.stringify(['packet', session, id]));
  const label = (kind: IdKind, native: string) => isUuid(native) ? local.short(kind, native) : native;
  const record = (ids: ModelIds, id: string) => isUuid(id) || /^\d+$/.test(id) ? ids.short('memory', id) : id;

  // Only for the extension's own structured receipts. Text, selectors, cursor entry IDs, checker IDs,
  // and the native records used to compute digests and validate approvals remain untouched.
  function json(details: unknown, records: ModelIds): string {
    return JSON.stringify(details, function (this: object, key, value: unknown) {
      switch (key) {
        case 'dependsOn': case 'evidenceIds': case 'targetIds': case 'replacementIds':
        case 'supersededBy': case 'invalidatedBy':
          return Array.isArray(value) ? value.map(id => record(records, id)) : value;
      }
      if (typeof value !== 'string') return value;
      switch (key) {
        case 'id': return Object.hasOwn(this, 'implementationDigest') ? value : record(records, value);
        case 'taskId': return record(Object.hasOwn(this, 'branchId') ? local : records, value);
        case 'startId': case 'recordId': return record(records, value);
        case 'sessionId': return sessions.short(value);
        case 'packetId': return label('packet', value);
        case 'approvalId': case 'revocationId': case 'consentId': return label('consent', value);
        default: return value;
      }
    });
  }
  return {
    local, packet, json,
    session: () => sessions.short(session),
    checkpoint: (id: string) => label('checkpoint', id),
    critic: (id: string) => label('critic', id),
    memory: (id: string) => local.resolve('memory', id),
    shortMemory: (id: string) => record(local, id),
  };
}

export type References = ReturnType<typeof references>;

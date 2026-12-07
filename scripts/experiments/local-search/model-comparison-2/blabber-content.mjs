/**
 * The messages of the fixture's Blabber server for the second comparison of models: rooms of which the asking
 * account is a member, and what other people posted there. Synthetic. `id` names a message for the questions
 * (`blabber:<id>`); `half` says for which half of the questions it was written (none: a message that answers nothing).
 * Importing this file does nothing.
 */
export const ROOMS = ['ops-floor', 'office'];
export const ACCOUNTS = { ASKING: { id: 'robin', name: 'Robin' }, OTHERS: [{ id: 'alice', name: 'Alice' }, { id: 'bruno', name: 'Bruno' }] };
const message = (id, half, room, account, nick, body) => ({ id, half, room, account, nick, body });
export const MESSAGES = [
  message('standup', null, 'ops-floor', 'alice', 'alice-ops', 'Reminder: the stand-up moves to 9:45 on Thursday, the big room is taken before.'),
  message('staging-certificates', 'dev', 'ops-floor', 'bruno', 'bruno-infra', 'For the record: the certificates of staging are renewed by the unit cert-renew-staging-weekly from now on, nobody does it by hand any more.'),
  message('build-cache-call', 'dev', 'ops-floor', 'alice', 'alice-ops', 'Agreed in today\'s call: the build cache keeps more history from now on. I put the number and the setting into shared memory as the record note-call-1207.'),
  message('weekend-pager', 'dev', 'ops-floor', 'bruno', 'bruno-infra', 'Whoever is on call this weekend: the pager forwards to the handset labelled osprey-spare until Monday morning.'),
  message('lunch', null, 'office', 'bruno', 'bruno', 'Lunch is at one today, the place on the corner.'),
  message('load-test-rig', 'held', 'ops-floor', 'bruno', 'bruno-infra', 'Decision from the call: the load tests of the gateway move to the rig basalt-rig-3 from next week on.'),
  message('cage-key', 'held', 'office', 'alice', 'alice', 'The key of the cage in the server room is with Ilse Varga this month; ask her before you go down.'),
  message('incident-review-recording', 'held', 'ops-floor', 'alice', 'alice-ops', 'The recording of yesterday\'s incident review is up in Manure as the artifact slate-review-0612.'),
  message('plotter-cyan', 'held', 'office', 'bruno', 'bruno', 'The big plotter in room 2.14 is out of cyan. The replacement cartridges are in the grey cabinet, on the shelf labelled inkwell-c7; order more when you take the last one.'),
  message('epipe-spool-writer', 'held', 'ops-floor', 'bruno', 'bruno-infra', 'If you see EPIPE at spool-writer.js:212 again: it is the log rotation. Start the writer with the option reopen-on-rotate and it stops.'),
  // The last message of each room is one in plain words: the service waits until a search by its words finds it.
  message('importer-review', null, 'ops-floor', 'alice', 'alice-ops', 'The review of the importer change is done; merge when the pipeline is green.'),
  message('charger', null, 'office', 'alice', 'alice', 'Who has the charger of the laptop in the meeting room? It is not in the drawer.'),
];

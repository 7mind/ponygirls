// Specified contracts of the addresses of Activity's sections (src/router.ts). Behavioral-Active Blackbox / Atomic;
// what the page does with them is checked in tests-browser/activity.mjs and activity-models.mjs.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ACTIVITY_SECTIONS, NO_PARAMS, formatRoute, parseFragment, type Fragment } from '../src/router.ts';

/** A fragment as its kind and, where it names a route, that route's own address. */
function read(hash: string): [Fragment['kind'], string | null] {
  const fragment = parseFragment(hash);
  return [fragment.kind, fragment.kind === 'route' || fragment.kind === 'moved' ? formatRoute(fragment.route) : null];
}

test('BA: the section Models has the address #/activity/models; the sections are five', () => {
  assert.deepEqual([...ACTIVITY_SECTIONS], ['overview', 'collectors', 'jobs', 'models', 'maintenance']);
  assert.deepEqual(read('#/activity/models'), ['route', '#/activity/models']);
  assert.equal(formatRoute({ view: 'activity', segments: ['models'], params: NO_PARAMS }), '#/activity/models');
});

test('BA: the section\'s earlier address, #/activity/usage, is read as moved to the section\'s address, with what follows it', () => {
  assert.deepEqual(read('#/activity/usage'), ['moved', '#/activity/models']);
  assert.deepEqual(read('#/activity/usage?b=2&a=1'), ['moved', '#/activity/models?a=1&b=2']);
  // The earlier address is read; the page writes no such address.
  assert.throws(() => formatRoute({ view: 'activity', segments: ['usage'], params: NO_PARAMS }), /Invalid route segments for activity/);
  for (const hash of ['#/activity/usage/more', '#/activity/Usage', '#/usage', '#/archive/usage']) assert.deepEqual(read(hash), ['invalid', null], hash);
});

test('BA: a fragment that begins #models is no address of this dashboard: its Models view owns none', () => {
  // The shared view is mounted in a page of the dashboard (an embedded outlet), which owns no fragment.
  for (const hash of ['#models', '#models/7d', '#models?range=1h']) assert.deepEqual(read(hash), ['invalid', null], hash);
  assert.deepEqual(read('#account/tokens'), ['account', null]);
});

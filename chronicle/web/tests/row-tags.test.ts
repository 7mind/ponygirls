import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { MORE_TAGS, ROW_TAG_BOUND, TAG_BOUND_NOTE, atTagBound, moreTagsLabel, tagsTooltip } from '../src/row-tags.ts';

const numbered = (count: number) => Array.from({ length: count }, (_, index) => `tag-${String(index).padStart(2, '0')}`);

test('specified: the bound of a row\'s tags is the server\'s (tests/archive-row-tags.json, which ArchiveIndexContract holds ArchiveRows.shownTags to)', () => {
  const shared = JSON.parse(readFileSync(new URL('../../tests/archive-row-tags.json', import.meta.url), 'utf8')) as { shownTags: number };
  assert.deepEqual(shared, { shownTags: 32 });
  assert.equal(ROW_TAG_BOUND, shared.shownTags);
});

test('specified: a row below the bound shows what it showed before the bound: the exact count after the first three, and its tags joined as the tooltip', () => {
  for (const count of [0, 1, 3]) assert.equal(moreTagsLabel(numbered(count), 3), null, `${count} tags`);
  assert.equal(moreTagsLabel(numbered(4), 3), '+1');
  assert.equal(moreTagsLabel(numbered(16), 3), '+13');
  assert.equal(moreTagsLabel(numbered(31), 3), '+28');
  for (const count of [0, 1, 4, 31]) {
    const tags = numbered(count);
    assert.equal(atTagBound(tags), false, `${count} tags`);
    assert.equal(tagsTooltip(tags), tags.join(', '), `${count} tags`);
  }
});

test('specified: a row at the bound says "or more" after its count and, in its tooltip, that its tags are the first 32 and that tag: finds the conversation by any', () => {
  const tags = numbered(32);
  assert.equal(atTagBound(tags), true);
  assert.equal(moreTagsLabel(tags, 3), '+29 or more');
  assert.equal(tagsTooltip(tags), `${tags.join(', ')}\nThe first 32 tags in alphabetical order; this conversation may have more. tag:"name" finds it by any of its tags.`);
  assert.equal(TAG_BOUND_NOTE, 'The first 32 tags in alphabetical order; this conversation may have more.');
  assert.equal(MORE_TAGS, 'more…');
});

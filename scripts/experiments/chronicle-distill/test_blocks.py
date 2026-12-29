"""Behavioral checks of the torch-free serving functions, not of a training run."""

import unittest

from blocks import block_units, decode_blocks, message_units, prepare, response
from corpus import window
from evidence import NEW, CONTINUE
from long_windows import Message, roll, split


BACKGROUND = [4, 0, 0]
BEGIN = [0, 4, 0]
KEEP = [0, 1, 4]
WEAK_SWITCH = [0, 2, 1.5]


class ServingTest(unittest.TestCase):
    def test_long_output_has_no_interior_starts_and_mixed_turns_keep_scalar_coordinates(self):
        output = '  + print("画面🙂")\n' * 40
        for role in ('t', 'a'):
            with self.subTest(role=role):
                source, _ = window('u+Examine the compiler trace.|' + role + '=' + output + '|d-🙂é|.+Plan a trip.')
                items = block_units(source)
                self.assertEqual(''.join(i.text for i in items), ''.join(f['text'] for f in source['fragments']))
                message = response(source, items, [BEGIN, KEEP, BACKGROUND, BEGIN], 1)
                first, notice, last = message['parts']
                self.assertEqual(first['start'], {'fragmentIndex': 0, 'scalarOffset': 0})
                self.assertEqual(first['end'], notice['start'])
                self.assertEqual(notice, dict(kind='Context', start={'fragmentIndex': 2, 'scalarOffset': 0},
                                              end={'fragmentIndex': 2, 'scalarOffset': len('🙂é\n')}))
                self.assertEqual(last['start'], notice['end'])
                self.assertEqual(last['end'], {'fragmentIndex': len(source['fragments']), 'scalarOffset': 0})
                self.assertFalse(last['continuePrevious'])
                self.assertNotIn('compiler', last['summary'])

    def test_margin_is_local_to_the_same_output_message(self):
        for role in 'tadu':
            source, _ = window(f'{role}+Initial request|.=Second line|.+Strong change|{role}+Independent message')
            items = block_units(source)
            logits = [KEEP, WEAK_SWITCH, BEGIN, WEAK_SWITCH]
            self.assertEqual(decode_blocks(source, items, logits, 0), [NEW, NEW, NEW, NEW])
            self.assertEqual(decode_blocks(source, items, logits, 1),
                             [NEW, CONTINUE if role in 'ta' else NEW, NEW, NEW])

    def test_window_seam_is_not_its_own_task_or_a_blanket_continuation(self):
        source, _ = window('pCollect orchard yields.|t=42 crates.')
        previous = source['previous']
        previous['updatedSummary'] = 'prior: prior: previous result'
        fragment = source['fragments'][0]
        items = block_units(source)
        self.assertEqual(decode_blocks(source, items, [WEAK_SWITCH], 1), [NEW])
        previous['sourceTail'][-1].update(role='tool', messageId=fragment['messageId'],
                                          messagePosition=fragment['messagePosition'])
        part, = response(source, items, [WEAK_SWITCH], 1)['parts']
        self.assertTrue(part['continuePrevious'])
        self.assertIn('orchard', part['summary'])
        self.assertIn('42 crates', part['summary'])
        self.assertNotIn('prior: prior:', part['summary'])
        self.assertNotIn('previous', part['tags'])
        self.assertEqual(decode_blocks(source, items, [BEGIN], 1), [NEW])

    def test_only_accepted_evidence_supplies_tags_and_bounded_notes(self):
        source, _ = window('p' + '🧮'*1000 + '|s-do-not-index|t=' + 'voltage \x01'*200)
        items = block_units(source)
        notice, part = response(source, items, [BACKGROUND, KEEP], 1)['parts']
        self.assertEqual(notice['kind'], 'Context')
        self.assertTrue(part['continuePrevious'])
        self.assertLessEqual(len(part['summary']), 1000)
        self.assertIn('voltage', part['tags'])
        self.assertNotIn('do-not-index', part['summary'])
        self.assertNotIn('do-not-index', part['tags'])
        self.assertEqual(len(set(part['tags'])), len(part['tags']))

    def test_compact_view_hides_the_middle_from_the_prompt_but_keeps_all_source(self):
        class ByteEncoding:
            def encode(self, text, *, add_special_tokens):
                return list(text.encode())

        text = 'preamble ' + 'abc' * 1500 + 'PRIVATE-MIDDLE' + 'z' * 2500 + ' tail'
        source = dict(fragments=next(split([Message('tool', text, 1)])).fragments, previous=None)
        items, ids, positions = prepare(ByteEncoding(), source, 4096)
        self.assertEqual(''.join(u.text for u in items), text)
        self.assertNotIn(b'PRIVATE-MIDDLE', bytes(ids))
        self.assertIn(b'preamble', bytes(ids))
        self.assertIn(b'tail', bytes(ids))
        self.assertEqual(positions, [len(ids)-1])
        self.assertEqual(prepare(ByteEncoding(), source, len(ids))[1], ids)
        with self.assertRaisesRegex(ValueError, 'slot'):
            prepare(ByteEncoding(), source, len(ids)-1)

    def test_dense_views_do_not_merge_messages_or_take_boundaries_from_human_turns(self):
        lines = 'x = 1\n' * 700
        messages = [Message(role, lines, 1) for role in ('tool', 'tool', 'assistant', 'user', 'developer')]
        windows = list(split(messages))
        self.assertEqual(len(windows), 1)
        items = message_units(dict(fragments=windows[0].fragments))
        self.assertEqual([x.text for x in items[:3]], [lines] * 3)
        for role in ('user', 'developer'):
            self.assertGreaterEqual(sum(u.role == role for u in items), lines.count('\n'))
        self.assertEqual(''.join(x.text for x in items), lines * len(messages))

    def test_blank_notices_do_not_open_a_task(self):
        source, _ = window('t-\n\n\n|d+Find the fault.')
        items = block_units(source)
        context, work = response(source, items, [BEGIN]*(len(items)-1) + [KEEP], 1)['parts']
        self.assertEqual(context['kind'], 'Context')
        self.assertFalse(work['continuePrevious'])

    def test_accepted_multibyte_carry_is_bounded_and_context_does_not_replace_it(self):
        messages = [Message('user', 'Measure the dam crest.', 1), Message('tool', '測定🙂\n' * 24000, 1)]
        previous = None
        counted = 0
        windows = list(split(messages))
        self.assertGreater(len(windows), 1)
        for w in windows:
            source = dict(fragments=w.fragments, previous=previous)
            items = message_units(source)
            pred = [KEEP] * len(items)
            part, = response(source, items, pred, 1)['parts']
            self.assertEqual(part['continuePrevious'], previous is not None)
            kind = 'continue' if previous else 'new'
            previous = roll(source, [[kind, len(w.fragments), 0, part['summary'], part['tags']]])
            counted += sum(len(f['text'].encode()) for f in w.fragments)
            tail = ''.join(t['text'] for t in previous['sourceTail']).encode()
            self.assertEqual(previous['sourceBytes'], counted)
            self.assertEqual(previous['omittedPrefixBytes'] + len(tail), counted)
            self.assertLessEqual(len(tail), 4096)
            self.assertTrue(messages[-1].text.encode().endswith(tail))
            self.assertIn('dam crest', previous['initialSummary'])
            self.assertNotIn('prior: prior:', previous['updatedSummary'])
        source, _ = window('s-Client online.')
        source['previous'] = previous
        self.assertEqual(roll(source, [['context', 1, 0]]), previous)
        replacement = roll(source, [['new', 1, 0, 'Investigate the console.', []]])
        self.assertNotEqual(replacement['initialSummary'], previous['initialSummary'])
        self.assertEqual(replacement['omittedPrefixBytes'], 0)

    def test_uncertain_or_missing_channels_are_not_valid_labels(self):
        source, _ = window('t+record')
        for bad in ([], [KEEP, KEEP], [[1, 2]], [[0, float('nan'), 1]], [[0, 1, float('inf')]]):
            with self.assertRaises(ValueError):
                response(source, block_units(source), bad, 1)


if __name__ == '__main__':
    unittest.main()

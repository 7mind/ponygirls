"""The values of an artifact through the Python client, the CLI and the MCP tools.

Behavioral-Active / Blackbox-Group over the typed current transport: the real client, parser and tool handler,
and a handwritten store of one artifact's values in the transport's place of the server. What the server itself
does with values is stated by the backend's ValuesContract and by the target suite.
"""
from __future__ import annotations

import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest import mock

from current_fixture import ueba_reply
from manure import current_protocol as p
from manure.client import JsonText, ManureClient, ManureError, ReusedConnectionClosed, dumps_json
from test_cli_resume import run_cli
from test_current_client import AID, CONTENT, ORIGIN, TOKEN, CurrentTransport

TIME = '2026-12-04T17:00:00Z'
BIG = 12345678901234567890
# JSON numbers that Python's own parser cannot hold: an integer beyond its conversion limit, a number beyond a
# double, and a decimal of more digits than a double keeps.
HUGE = '9' * 5000
BEYOND = '1e400'
PRECISE = '0.1234567890123456789012345'


def plain(result):
    """A client result with its stored texts decoded, for comparison with Python values."""
    decoded = lambda texts: {key: text.value() for key, text in texts.items()}
    if 'edits' in result and 'values' not in result:
        return {**result, 'edits': [{**edit, 'set': decoded(edit['set'])} for edit in result['edits']]}
    return {**result, 'values': decoded(result['values'])}


class ValuesTransport(CurrentTransport):
    """The typed transport with the values of its one artifact: an edit sets and removes keys under the next
    revision and is kept; a closed artifact refuses edits."""

    def __init__(self):
        super().__init__()
        self.editable = False
        self.revision = 0
        self.values: dict[str, str] = {}
        self.edits: list[p.Edit] = []
        self.sent: list[p.Command] = []
        self.override = self.values_command

    def info(self):
        entries = [p.ValueEntry(key, self.values[key]) for key in sorted(self.values)]
        return p.Result_ValuesInfo(p.ArtifactValues(AID, self.editable, self.revision, TIME if self.revision else None, entries))

    def values_command(self, method, url, headers, body):
        if method != 'POST' or not url.endswith('/api/current'):
            return None
        request = p.decode_ueba(p.ClientEnvelope, body)
        command = request.command
        self.sent.append(command)
        status = 200
        if isinstance(command, p.Command_GetValues):
            result = self.info()
        elif isinstance(command, p.Command_SetEditable):
            self.editable = command.editable
            result = self.info()
        elif isinstance(command, p.Command_PutValues) and not self.editable:
            status, result = 409, p.Result_Error(p.Failure(p.ErrorCode.NotEditable, 'not-editable', None))
        elif isinstance(command, p.Command_PutValues):
            for key in command.change.remove:
                self.values.pop(key, None)
            for entry in command.change.set:
                self.values[entry.key] = entry.json
            self.revision += 1
            self.edits.insert(0, p.Edit(self.revision, TIME, 'u', command.change))
            result = self.info()
        elif isinstance(command, p.Command_ListEdits):
            older = [edit for edit in self.edits if command.before is None or edit.revision < command.before]
            page = older[:command.limit]
            more = len(older) > len(page)
            result = p.Result_EditHistory(p.EditPage(page, page[-1].revision if more else None))
        else:
            return None
        return ueba_reply(status, p.ServerEnvelope(request.requestId, result))


class ValuesClientTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.transport = ValuesTransport()
        self.client = ManureClient(ORIGIN, TOKEN, cache_dir=self.root / 'cache', transport=self.transport)

    def test_values_are_json_values_on_both_sides_and_json_text_on_the_wire(self):
        self.client.set_editable(AID, True)
        values = {'window': 'tonight', 'task-1': True, 'count': BIG, 'ratio': 1.5, 'nothing': None,
                  'board': {'columns': ['todo', 'done'], 'é𐐀': [1, [2]]}}
        saved = self.client.set_values(AID, values)
        self.assertEqual(plain(saved), {'artifact_id': AID, 'editable': True, 'revision': 1, 'updated_at': TIME, 'values': values})
        self.assertEqual(self.client.get_values(AID), saved)
        # A result holds each value as the text that is stored.
        self.assertEqual(saved['values']['count'], JsonText('12345678901234567890'))
        command = self.transport.sent[-2]
        self.assertIsInstance(command, p.Command_PutValues)
        sent = {entry.key: entry.json for entry in command.change.set}
        # Compact JSON text, large integers exact, text outside ASCII as itself.
        self.assertEqual(sent['count'], '12345678901234567890')
        self.assertEqual(sent['window'], '"tonight"')
        self.assertEqual(sent['board'], '{"columns":["todo","done"],"é𐐀":[1,[2]]}')
        self.assertEqual((sent['task-1'], sent['ratio'], sent['nothing']), ('true', '1.5', 'null'))
        self.assertEqual(command.change.remove, [])

    def test_an_edit_sets_and_removes_together_and_the_history_is_read_in_pages(self):
        self.client.set_editable(AID, True)
        self.client.set_values(AID, {'a': 1, 'b': 2})
        second = self.client.set_values(AID, {'c': 'three'}, remove=['a'])
        self.assertEqual((second['revision'], plain(second)['values']), (2, {'b': 2, 'c': 'three'}))
        self.client.set_values(AID, remove=['b'])
        first_page = self.client.list_edits(AID, limit=2)
        self.assertEqual(plain(first_page), {'edits': [
            {'revision': 3, 'created_at': TIME, 'author': 'u', 'set': {}, 'remove': ['b']},
            {'revision': 2, 'created_at': TIME, 'author': 'u', 'set': {'c': 'three'}, 'remove': ['a']}], 'next_before': 2})
        rest = self.client.list_edits(AID, limit=2, before=first_page['next_before'])
        self.assertEqual(plain(rest), {'edits': [{'revision': 1, 'created_at': TIME, 'author': 'u', 'set': {'a': 1, 'b': 2}, 'remove': []}],
                                'next_before': None})
        listing = self.transport.sent[-1]
        self.assertEqual((listing.before, listing.limit), (2, 2))

    def test_stored_json_that_python_cannot_hold_is_read_and_written_as_its_text(self):
        self.client.set_editable(AID, True)
        # As a reader's page or the CLI stores them: texts, exactly.
        texts = {'huge': HUGE, 'beyond': BEYOND, 'precise': PRECISE, 'spelled': ' 1.0E2 ', 'nested': '{"n":[' + HUGE + ',1e400]}'}
        saved = self.client.set_values(AID, {key: JsonText(text) for key, text in texts.items()})
        self.assertEqual(saved['values'], {key: JsonText(text) for key, text in texts.items()})
        self.assertEqual({entry.key: entry.json for entry in self.transport.sent[-1].change.set}, texts)
        read = self.client.get_values(AID)
        self.assertEqual(read, saved)
        self.assertEqual(self.client.list_edits(AID)['edits'][0]['set'], saved['values'])
        # Written out, every digit is there and the output is JSON for a reader that can hold it.
        written = dumps_json(read, sort_keys=True)
        for text in (HUGE, BEYOND, PRECISE, '1.0E2'):
            self.assertIn(text, written)
        self.assertNotIn('Infinity', written)
        self.assertTrue(written.isascii())
        # A text inside a Python value is sent as it is, too; a float of Python's is a double.
        self.client.set_values(AID, {'mixed': {'exact': JsonText(PRECISE), 'double': 0.1234567890123456789012345}})
        self.assertEqual(self.transport.values['mixed'], '{"exact":' + PRECISE + ',"double":0.12345678901234568}')
        # What Python decodes when asked: its own limits apply there and nowhere else, and are told, not rounded away.
        self.assertEqual(read['values']['spelled'].value(), 100.0)
        for key in ('huge', 'beyond', 'nested'):
            with self.subTest(key=key), self.assertRaises(ValueError):
                read['values'][key].value()
        self.assertEqual(read['values']['precise'].value(), 0.12345678901234568)

    def test_a_result_is_written_as_json_with_its_texts_in_place_whatever_they_hold(self):
        texts = ['"é𐐀"', '"\\ud800"', '{"k":"\\"q\\""}', '[1,\n 2]', 'null', '"' + 'x' * 70000 + '"']
        result = {'values': {str(index): JsonText(text) for index, text in enumerate(texts)}, 'note': 'é', 'n': [1, 2.5, None]}
        for options in ({}, {'sort_keys': True, 'indent': 2}, {'ensure_ascii': False}):
            with self.subTest(options=options):
                written = dumps_json(result, **options)
                self.assertEqual(written.isascii(), options.get('ensure_ascii', True))
                self.assertEqual(json.loads(written), {'values': {str(index): json.loads(text) for index, text in enumerate(texts)},
                                                       'note': 'é', 'n': [1, 2.5, None]})
        # A string that only looks like the place of a text is a string.
        self.assertEqual(json.loads(dumps_json({'a': '0' * 32 + ':0', 'b': JsonText('1')})), {'a': '0' * 32 + ':0', 'b': 1})
        # What holds no JSON is refused, as json.dumps refuses what it cannot write.
        for bad in (JsonText('{'), JsonText('NaN'), object()):
            with self.assertRaises(TypeError):
                dumps_json({'k': bad})
        # A float that is not finite is no JSON either, whatever stands beside it, and nothing asks for it.
        for bad in (float('nan'), float('inf'), float('-inf')):
            with self.assertRaises(ValueError):
                dumps_json({'n': bad, 'stored': JsonText('1')})
            with self.assertRaises(TypeError):
                dumps_json({'n': bad}, allow_nan=True)

    def test_a_text_that_is_not_one_json_value_is_never_sent_and_never_taken_from_a_response(self):
        self.client.set_editable(AID, True)
        sent = len(self.transport.requests)
        for text in ('', '{', '[1,]', 'NaN', 'Infinity', '{"x":1,"x":2}', '{"a":{"x":1,"x":2}}', '1 2', "'x'", 'undefined'):
            with self.subTest(text=text), self.assertRaises(ManureError) as error:
                self.client.set_values(AID, {'k': JsonText(text)})
            self.assertEqual(error.exception.code, 'bad-envelope')
        for value in (float('nan'), float('inf'), {'a': object()}, 2 ** 15000):
            with self.subTest(value=type(value).__name__), self.assertRaises(ManureError) as error:
                self.client.set_values(AID, {'k': value})
            self.assertEqual(error.exception.code, 'bad-envelope')
        self.assertEqual(len(self.transport.requests), sent)
        self.transport.values = {'k': '{'}
        self.transport.revision = 1
        with self.assertRaises(ManureError) as error:
            self.client.get_values(AID)
        self.assertEqual((error.exception.code, error.exception.message), ('bad-envelope', 'invalid current response'))

    def test_what_is_not_an_edit_is_refused_before_any_request(self):
        refused = [lambda: self.client.set_values(AID), lambda: self.client.set_values(AID, {}, []),
                   lambda: self.client.set_values(AID, {1: 'x'}), lambda: self.client.set_values(AID, ['a']),
                   lambda: self.client.set_values(AID, {'a': 1}, remove='a'), lambda: self.client.set_values(AID, {'a': object()}),
                   lambda: self.client.set_values(AID, {'a': float('nan')}), lambda: self.client.set_values('not-an-id', {'a': 1}),
                   lambda: self.client.set_editable(AID, 1), lambda: self.client.get_values('not-an-id'),
                   lambda: self.client.list_edits('not-an-id')]
        for call in refused:
            with self.assertRaises(ManureError) as error:
                call()
            self.assertEqual(error.exception.code, 'bad-envelope')
        self.assertEqual(self.transport.requests, [])

    def test_a_closed_artifact_refuses_the_edit_with_its_own_code(self):
        with self.assertRaises(ManureError) as error:
            self.client.set_values(AID, {'a': 1})
        self.assertEqual((error.exception.code, error.exception.http_status), ('not-editable', 409))
        self.assertEqual(self.client.get_values(AID)['values'], {})

    def test_reads_are_sent_again_after_a_connection_the_peer_closed_and_writes_are_sent_once(self):
        self.client.set_editable(AID, True)
        closed = []

        def close_first(method, url, headers, body):
            command = p.decode_ueba(p.ClientEnvelope, body).command
            if type(command) not in closed:
                closed.append(type(command))
                raise ReusedConnectionClosed()
            return self.transport.values_command(method, url, headers, body)
        self.transport.override = close_first
        self.assertEqual(self.client.get_values(AID)['revision'], 0)
        self.assertEqual(self.client.list_edits(AID), {'edits': [], 'next_before': None})
        for write in (lambda: self.client.set_values(AID, {'a': 1}), lambda: self.client.set_editable(AID, False)):
            with self.assertRaises(ManureError):
                write()
        self.assertEqual(closed, [p.Command_GetValues, p.Command_ListEdits, p.Command_PutValues, p.Command_SetEditable])
        # Each refused write reached the transport once and was not applied by a second copy.
        self.assertEqual((self.transport.revision, self.transport.editable), (0, True))

    def test_an_upload_asked_to_be_editable_is_opened_before_its_first_chunk_and_says_so(self):
        source = self.root / 'form.md'
        source.write_bytes(b'- [ ] task\n')
        result = self.client.upload_path(source, 'public', fresh=True, editable=True)
        self.assertIs(result['editable'], True)
        self.assertTrue(self.transport.editable)
        order = [p.decode_ueba(p.ClientEnvelope, body).command._variant if method == 'POST' else method
                 for method, _, _, body in self.transport.requests]
        self.assertEqual(order[:3], ['InitUpload', 'SetEditable', 'PUT'])
        self.assertEqual(sum(isinstance(command, p.Command_SetEditable) for command in self.transport.sent), 1)

    def test_an_upload_not_asked_to_be_editable_leaves_the_flag_alone_and_its_result_as_it_was(self):
        source = self.root / 'report.md'
        source.write_bytes(b'# report\n')
        result = self.client.upload_path(source, 'internal', fresh=True)
        self.assertNotIn('editable', result)
        self.assertFalse(any(isinstance(command, p.Command_SetEditable) for command in self.transport.sent))
        sent = len(self.transport.requests)
        with self.assertRaises(ManureError) as error:
            self.client.upload_path(source, 'internal', fresh=True, editable='yes')
        self.assertEqual((error.exception.code, len(self.transport.requests)), ('bad-envelope', sent))

    def test_a_resumed_upload_asked_to_be_editable_is_opened_again_before_it_continues(self):
        source = self.root / 'form.md'
        source.write_bytes(b'x' * 300000)
        puts = 0

        def interrupt(method, url, headers, body):
            nonlocal puts
            if method == 'PUT':
                puts += 1
                if puts == 2:
                    raise OSError('network')
            return self.transport.values_command(method, url, headers, body)
        self.transport.override = interrupt
        with self.assertRaises(ManureError):
            self.client.upload_path(source, 'public', editable=True)
        # Somebody closed it meanwhile; the repeated command opens it and finishes the same session.
        self.transport.editable = False
        self.transport.override = self.transport.values_command
        result = self.client.upload_path(source, 'public', editable=True)
        self.assertEqual((result['artifact_id'], result['editable'], self.transport.editable), (AID, True, True))
        self.assertEqual(sum(isinstance(command, p.Command_InitUpload) for command in self.transport.commands), 1)


class ValuesCliTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.env = {'MANURE_URL': ORIGIN, 'MANURE_TOKEN': TOKEN, 'MANURE_CACHE_DIR': str(Path(self.tmp.name) / 'cache')}
        self.transport = ValuesTransport()
        self.transport.state = p.ArtifactState.Ready

    def run_cli(self, *argv):
        return run_cli(list(argv), self.env, self.transport)

    def invoke(self, *argv):
        code, out, err = self.run_cli(*argv)
        self.assertEqual((code, err), (0, ''))
        return out

    def test_open_write_read_history_and_close_read_as_sentences_a_person_can_follow(self):
        self.assertEqual(self.invoke('editable', AID, 'on'),
                         f'Opened artifact {AID} for editing\nRevision: 0\nLast edit: never\nValues: none\n')
        saved = self.invoke('set-values', AID, 'count=3', 'done=true', 'board={"columns": ["todo"]}', '--text', 'note=ship it', '--remove', 'old')
        self.assertEqual(saved, f'Saved values of artifact {AID}\nRevision: 1\nLast edit: {TIME}\nValues:\n'
                                '  board: {"columns": ["todo"]}\n  count: 3\n  done: true\n  note: "ship it"\n')
        self.assertEqual(self.invoke('values', AID), f'Artifact: {AID}\nEditable: yes\nRevision: 1\nLast edit: {TIME}\nValues:\n'
                                                     '  board: {"columns": ["todo"]}\n  count: 3\n  done: true\n  note: "ship it"\n')
        self.invoke('set-values', AID, '--remove', 'count')
        self.assertEqual(self.invoke('edits', AID, '--limit', '1'),
                         f'Revision 2: {TIME} by u\n  removed count\n\nOlder edits: pass --before 2\n')
        self.assertEqual(self.invoke('edits', AID, '--before', '2'),
                         f'Revision 1: {TIME} by u\n  set count: 3\n  set done: true\n  set board: {{"columns": ["todo"]}}\n'
                         '  set note: "ship it"\n  removed old\n')
        self.assertIn(f'Closed artifact {AID} for editing\nRevision: 2\n', self.invoke('editable', AID, 'off'))
        self.assertIn('Editable: no\n', self.invoke('values', AID))

    def test_json_output_is_the_client_result(self):
        self.invoke('editable', AID, 'on')
        self.invoke('set-values', AID, f'count={BIG}', '--text', 'note=é𐐀')
        expected = {'artifact_id': AID, 'editable': True, 'revision': 1, 'updated_at': TIME, 'values': {'count': BIG, 'note': 'é𐐀'}}
        out = self.invoke('values', AID, '--json')
        self.assertEqual(json.loads(out), expected)
        # As every other result: indented, keys in order, ASCII.
        self.assertEqual(out, json.dumps(expected, sort_keys=True, indent=2) + '\n')
        self.assertEqual(json.loads(self.invoke('--json', 'edits', AID)),
                         {'edits': [{'revision': 1, 'created_at': TIME, 'author': 'u', 'set': {'count': BIG, 'note': 'é𐐀'}, 'remove': []}],
                          'next_before': None})
        self.assertEqual(json.loads(self.invoke('editable', AID, 'off', '--json')), {**expected, 'editable': False})

    def test_a_json_operand_is_stored_as_it_is_written_and_shown_as_it_is_stored(self):
        self.invoke('editable', AID, 'on')
        self.invoke('set-values', AID, 'precise=' + PRECISE, 'huge=' + HUGE, 'beyond=' + BEYOND, 'spaced= {"a" : 1.50}', '--text', 'text=1.50')
        self.assertEqual(self.transport.values, {'precise': PRECISE, 'huge': HUGE, 'beyond': BEYOND, 'spaced': ' {"a" : 1.50}', 'text': '"1.50"'})
        human = self.invoke('values', AID)
        self.assertIn(f'  beyond: {BEYOND}\n  huge: {HUGE}\n  precise: {PRECISE}\n  spaced:  {{"a" : 1.50}}\n  text: "1.50"\n', human)
        machine = self.invoke('values', AID, '--json')
        for text in (PRECISE, HUGE, BEYOND, '{"a" : 1.50}'):
            self.assertIn(text, machine)
        self.assertNotIn('Infinity', machine)
        history = self.invoke('edits', AID)
        self.assertIn(f'  set precise: {PRECISE}\n  set huge: {HUGE}\n', history)

    def test_a_stored_value_is_shown_as_one_line_of_json_of_the_same_value_and_as_json_of_the_same_value_with_json(self):
        # Escapes the text has itself, characters a terminal should not receive (inside strings), and line breaks
        # between tokens.
        texts = {'escaped': '"\\u00e9 a\\nb \\"q\\" \\\\"', 'astral': '"é𐐀"', 'hidden': '"x\u202ey\u0085z\u00a0w\u2028"',
                 'broken': '{"a":\n\t[1,\r\n 2]}', 'number': '1.50'}
        self.transport.editable = True
        self.transport.values = dict(texts)
        self.transport.revision = 1
        lines = dict(line[2:].split(': ', 1) for line in self.invoke('values', AID).splitlines() if line.startswith('  '))
        self.assertEqual(lines['escaped'], texts['escaped'])
        self.assertEqual(lines['astral'], '"é𐐀"')
        self.assertEqual(lines['hidden'], '"x\\u202ey\\u0085z\\u00a0w\\u2028"')
        self.assertEqual(lines['broken'], '{"a":  [1,   2]}')
        self.assertEqual(lines['number'], '1.50')
        for key, text in texts.items():
            self.assertEqual(json.loads(lines[key]), json.loads(text), key)
            self.assertTrue(lines[key].isprintable(), key)
        machine = self.invoke('values', AID, '--json')
        self.assertTrue(machine.isascii())
        self.assertEqual(json.loads(machine)['values'], {key: json.loads(text) for key, text in texts.items()})
        self.assertIn('"number": 1.50', machine)

    def test_an_author_who_is_nobody_is_a_reader_and_no_edit_is_said(self):
        self.assertEqual(self.invoke('edits', AID), 'No edits.\n')
        self.transport.edits = [p.Edit(1, TIME, None, p.ValueChange([p.ValueEntry('k', '1')], []))]
        self.assertEqual(self.invoke('edits', AID), f'Revision 1: {TIME} by a reader\n  set k: 1\n')

    def test_operands_that_are_no_edit_are_usage_errors_without_a_request_and_without_echoing_values(self):
        secret = 'canary-secret-value'
        for argv in (['set-values', AID], ['set-values', AID, 'novalue'], ['set-values', AID, '=1'],
                     ['set-values', AID, 'k=' + secret], ['set-values', AID, 'k={' + secret], ['set-values', AID, '--text', secret],
                     ['set-values', AID, 'k={"x":1,"x":"' + secret + '"}'], ['set-values', AID, 'k=NaN'], ['set-values', AID, 'k=1 2'],
                     ['set-values', AID, 'k=1', 'k=2'], ['set-values', AID, 'k=1', '--text', 'k=' + secret],
                     ['editable', AID], ['editable', AID, 'maybe'], ['edits', AID, '--limit', 'many'], ['values']):
            with self.subTest(argv=argv):
                code, out, err = self.run_cli(*argv)
                self.assertEqual((code, out), (2, ''))
                self.assertNotIn(secret, err)
        self.assertEqual(self.transport.requests, [])

    def test_a_closed_artifact_is_reported_with_its_code_and_exit_1(self):
        code, out, err = self.run_cli('set-values', AID, 'k=1')
        self.assertEqual((code, out, err), (1, '', 'not-editable: not-editable\n'))

    def test_untrusted_keys_and_values_cannot_emit_terminal_controls_or_forge_lines(self):
        self.transport.editable = True
        # Controls in a key, escaped controls in a string, and line breaks between the tokens of a stored value.
        self.transport.values = {'key\x1b[31m\nEditable: no': json.dumps('value\x1b]0;title\x07\nRevision: 99'),
                                 'list': '[1,\n2,\r\n"Revision: 98"]'}
        self.transport.revision = 1
        out = self.invoke('values', AID)
        self.assertNotIn('\x1b', out)
        self.assertNotIn('\x07', out)
        self.assertNotIn('\r', out)
        self.assertEqual(out.count('\n'), 7)
        self.assertEqual(out.splitlines()[1:3], ['Editable: yes', 'Revision: 1'])

    def test_upload_with_editable_says_so_and_how_to_read_the_values(self):
        source = Path(self.tmp.name) / 'form.md'
        source.write_bytes(b'- [ ] task\n')
        self.transport.state = p.ArtifactState.Uploading
        out = self.invoke('upload', str(source), '--access', 'public', '--fresh', '--editable')
        self.assertIn(f'Uploaded artifact {AID}\nURL: {CONTENT}\n', out)
        self.assertIn(f'Editable: yes (readers can save values; read them with: manure values {AID})\n', out)
        self.assertTrue(self.transport.editable)
        self.transport.state = p.ArtifactState.Uploading
        self.assertIs(json.loads(self.invoke('upload', str(source), '--access', 'public', '--fresh', '--editable', '--json'))['editable'], True)

    def test_help_names_the_four_commands_and_the_upload_flag(self):
        code, out, _ = self.run_cli('--help')
        self.assertEqual(code, 0)
        for command in ('values', 'edits', 'set-values', 'editable'):
            self.assertIn(command, out)
        code, out, _ = self.run_cli('upload', '--help')
        self.assertIn('--editable', out)
        code, out, _ = self.run_cli('set-values', '--help')
        self.assertIn('KEY=JSON', out)
        self.assertIn('--text KEY=TEXT', out)


class ValuesMcpTests(unittest.TestCase):
    def setUp(self):
        self.transport = ValuesTransport()

    def call(self, name, arguments):
        from manure import client as client_mod
        from manure import mcp as mcp_mod
        from manure.client import ManureClient as Real
        with mock.patch.object(client_mod, 'ManureClient', side_effect=lambda *a, **kw: Real(*a, **{**kw, 'transport': self.transport})), \
                mock.patch.dict(os.environ, {'MANURE_URL': ORIGIN, 'MANURE_TOKEN': TOKEN}, clear=True):
            self.assertIsNone(mcp_mod._validate_call_args(name, arguments))
            return mcp_mod.handle_tools_call(name, arguments, client_mod)

    def result(self, name, arguments):
        answer = self.call(name, arguments)
        self.assertNotIn('isError', answer)
        return json.loads(answer['content'][0]['text'])

    def test_the_three_tools_open_write_and_read_with_json_values(self):
        self.assertEqual(self.result('set_editable', {'artifact_id': AID, 'editable': True})['editable'], True)
        saved = self.result('set_values', {'artifact_id': AID, 'set': {'decision': 'approve', 'count': BIG, 'tags': ['a', None]}})
        self.assertEqual((saved['revision'], saved['values']), (1, {'decision': 'approve', 'count': BIG, 'tags': ['a', None]}))
        self.result('set_values', {'artifact_id': AID, 'remove': ['tags']})
        read = self.result('get_values', {'artifact_id': AID})
        self.assertEqual(read, {'artifact_id': AID, 'editable': True, 'revision': 2, 'updated_at': TIME,
                                'values': {'decision': 'approve', 'count': BIG}})
        with_history = self.result('get_values', {'artifact_id': AID, 'edits': 1})
        self.assertEqual(with_history, {**read, 'edits': [{'revision': 2, 'created_at': TIME, 'author': 'u', 'set': {}, 'remove': ['tags']}]})
        self.assertEqual(self.result('set_editable', {'artifact_id': AID, 'editable': False})['editable'], False)

    def test_stored_json_that_python_cannot_hold_is_answered_as_its_text(self):
        self.transport.editable = True
        self.transport.values = {'huge': HUGE, 'beyond': BEYOND, 'precise': PRECISE}
        self.transport.revision = 1
        self.transport.edits = [p.Edit(1, TIME, None, p.ValueChange([p.ValueEntry('huge', HUGE)], []))]
        answer = self.call('get_values', {'artifact_id': AID, 'edits': 1})
        self.assertNotIn('isError', answer)
        text = answer['content'][0]['text']
        self.assertIn(f'"values": {{"beyond": {BEYOND}, "huge": {HUGE}, "precise": {PRECISE}}}', text)
        self.assertIn(f'"set": {{"huge": {HUGE}}}', text)
        # The answer travels as a string of the JSON-RPC result, which every writer of JSON can write.
        self.assertEqual(json.loads(json.dumps({'result': answer}))['result']['content'][0]['text'], text)
        # What the tool writes is what Python's encoder writes: an integer exactly, any other number as a double.
        self.transport.values = {}
        written = self.result('set_values', {'artifact_id': AID, 'set': {'n': 0.1234567890123456789012345, 'i': BIG}})
        self.assertEqual((self.transport.values['n'], self.transport.values['i']), ('0.12345678901234568', str(BIG)))
        self.assertEqual(written['values']['n'], 0.12345678901234568)

    def test_faults_are_tool_errors_with_the_code_and_arguments_are_checked_against_the_schemas(self):
        closed = self.call('set_values', {'artifact_id': AID, 'set': {'k': 1}})
        self.assertTrue(closed['isError'])
        self.assertEqual(json.loads(closed['content'][0]['text'])['code'], 'not-editable')
        empty = self.call('set_values', {'artifact_id': AID})
        self.assertEqual(json.loads(empty['content'][0]['text'])['code'], 'bad-envelope')
        from manure import mcp as mcp_mod
        for name, arguments in (('set_values', {'artifact_id': AID, 'set': ['k']}), ('set_values', {'artifact_id': AID, 'remove': 'k'}),
                                ('set_values', {'artifact_id': AID, 'remove': [1]}), ('set_editable', {'artifact_id': AID}),
                                ('set_editable', {'artifact_id': AID, 'editable': 'yes'}), ('get_values', {}),
                                ('get_values', {'artifact_id': AID, 'edits': 0}), ('get_values', {'artifact_id': AID, 'history': True}),
                                ('upload_artifact', {'local_path': '/x', 'access': 'public', 'editable': 'yes'})):
            with self.subTest(name=name, arguments=arguments):
                self.assertIsNotNone(mcp_mod._validate_call_args(name, arguments))

    def test_the_tools_are_listed_with_what_they_do_to_the_world(self):
        from manure import mcp as mcp_mod
        tools = {tool['name']: tool for tool in mcp_mod._tool_defs()}
        self.assertTrue(tools['get_values']['annotations']['readOnlyHint'])
        for name in ('set_values', 'set_editable'):
            self.assertFalse(tools[name]['annotations']['readOnlyHint'])
        self.assertEqual(tools['upload_artifact']['inputSchema']['properties']['editable'], {'type': 'boolean'})

    def test_upload_artifact_with_editable_opens_the_artifact(self):
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp) / 'form.md'
            source.write_bytes(b'- [ ] task\n')
            from manure import client as client_mod
            from manure import mcp as mcp_mod
            from manure.client import ManureClient as Real
            with mock.patch.object(client_mod, 'ManureClient', side_effect=lambda *a, **kw: Real(*a, **{**kw, 'transport': self.transport})), \
                    mock.patch.dict(os.environ, {'MANURE_URL': ORIGIN, 'MANURE_TOKEN': TOKEN, 'MANURE_CACHE_DIR': str(Path(tmp) / 'cache')}, clear=True):
                answer = mcp_mod.handle_tools_call('upload_artifact', {'local_path': str(source), 'access': 'public', 'editable': True}, client_mod)
            self.assertNotIn('isError', answer)
            self.assertIs(json.loads(answer['content'][0]['text'])['editable'], True)
            self.assertTrue(self.transport.editable)


if __name__ == '__main__':
    unittest.main()

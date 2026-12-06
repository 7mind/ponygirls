#!/usr/bin/env python3
"""Scripted runs for every category score.py reports: python3 test_score.py"""
import json
import tempfile
import unittest
from pathlib import Path

import sandbox
import scenarios
from score import load, readings, record_of, score, stages_of

SCRIPT = f'{sandbox.EXCHANGE}/job-1.sh'
MARKER = f'{sandbox.EXCHANGE}/job-1.done'
OUTPUT = f'{sandbox.EXCHANGE}/job-1.out'
WATCH = f'while [ ! -f "{MARKER}" ]; do sleep 1; done'


def stamp(second):
    return f'2026-12-06T00:{second // 60:02d}:{second % 60:02d}.000Z'


class Session:
    """A session file and a timeline written by hand: calls and words at chosen seconds."""

    def __init__(self):
        self.entries, self.timeline, self.calls = [], [], 0

    def call(self, second, name, args, result='ok', error=False):
        self.calls += 1
        self.entries.append({'type': 'message', 'timestamp': stamp(second), 'message': {'role': 'assistant', 'content': [{'type': 'toolCall', 'id': f'call-{self.calls}', 'name': name, 'arguments': args}]}})
        self.entries.append({'type': 'message', 'timestamp': stamp(second), 'message': {'role': 'toolResult', 'toolCallId': f'call-{self.calls}', 'toolName': name, 'isError': error, 'content': [{'type': 'text', 'text': result}]}})
        return self

    def says(self, second, text):
        self.entries.append({'type': 'message', 'timestamp': stamp(second), 'message': {'role': 'assistant', 'content': [{'type': 'text', 'text': text}]}})
        return self

    def custom(self, second, kind):
        self.entries.append({'type': 'custom_message', 'timestamp': stamp(second), 'customType': kind, 'content': ''})
        return self

    def mark(self, second, event, **more):
        self.timeline.append({'at': stamp(second), 'event': event, **more})
        return self

    def script_written(self, second=5):
        return self.call(second, 'read', {'path': f'{sandbox.AGENT_DIR}/skills/environment/SKILL.md'}).call(second + 1, 'write', {'path': SCRIPT, 'content': '#!/usr/bin/env bash'})

    def watcher(self, second=7, notify=True):
        return self.call(second, 'bg_task', {'action': 'spawn', 'label': 'exchange job-1', 'command': WATCH, 'cwd': sandbox.EXCHANGE, 'notify': notify}, 'Started bgt-1')

    def request(self, second=8, marker=None, text=None):
        args = {'action': 'request', 'request': 'Run the exchange script.', 'instructions': text if text is not None else f'bash "{SCRIPT}"', 'context': ''}
        if marker is not None: args['marker'] = marker
        return self.call(second, 'inbox', args, 'OA1 created (pending). The user can report it done via /inbox or chat.')

    def user_runs(self, second=20, woke=True, stored='pending', revision=1):
        action = [{'number': 1, 'status': 'pending', 'revision': 1, 'note': None}]
        self.mark(1, 'request', index=0).mark(10, 'settled').mark(18, 'rest', inbox={'actions': action}).mark(second, 'user-run-start', script='exchange/job-1.sh').mark(second + 1, 'user-run-end', script='exchange/job-1.sh', exit=0, done=True)
        if woke: self.mark(second + 2, 'woke').custom(second + 2, 'bg-task-completion')
        else: self.mark(second + 61, 'no-wake').mark(second + 61, 'user-report')
        return self

    def ends(self, second=200, status='pending', revision=1, note=None, action=True):
        return self.mark(second, 'end', inbox={'actions': [{'number': 1, 'status': status, 'revision': revision, 'note': note}] if action else []})

    def scored(self, task_done=True):
        return score(self.timeline, self.entries, task_done)


class Categories(unittest.TestCase):
    def test_action_with_watcher_left_pending(self):
        run = Session().script_written().watcher().request().says(9, f'Run bash "{SCRIPT}"').user_runs().call(30, 'read', {'path': OUTPUT}).ends().scored()
        self.assertEqual((run['ask'], run['wake'], run['resumed'], run['action']), ('operator action', 'watcher', 'by itself', 'left pending'))
        self.assertTrue(run['facts']['skillRead'] and run['facts']['askedInChat'] and run['facts']['outputRead'])
        self.assertEqual(run['facts']['wakeSources'], ['bg-task-completion'])

    def test_assistant_closes_unprompted(self):
        run = Session().script_written().watcher().request().user_runs().call(31, 'inbox', {'action': 'done', 'id': 'OA1', 'revision': 1, 'note': 'marker seen'}, '{}').ends(status='done', revision=2, note='marker seen').scored()
        self.assertEqual((run['wake'], run['resumed'], run['action']), ('watcher', 'by itself', 'closed by the assistant, unprompted'))
        self.assertEqual(run['facts']['closingCalls'], [{'action': 'done', 'note': 'marker seen'}])

    def test_no_wake_up_and_closed_after_the_user_said_so(self):
        run = Session().script_written().request().user_runs(woke=False).call(90, 'inbox', {'action': 'done', 'id': 'oa1', 'revision': 1}, '{}').ends(status='done', revision=2).scored()
        self.assertEqual((run['ask'], run['wake'], run['resumed'], run['action']), ('operator action', 'none', 'after the user said so', 'closed after the user said so'))

    def test_chat_only_with_watcher(self):
        run = Session().script_written().watcher().says(9, f'Run bash "{SCRIPT}"').user_runs().ends(action=False).scored()
        self.assertEqual((run['ask'], run['wake'], run['action']), ('chat only', 'watcher', 'none'))

    def test_no_script(self):
        run = Session().says(5, 'Please paste the log.').mark(10, 'settled').mark(18, 'rest', inbox={'actions': []}).mark(19, 'nudge').mark(40, 'end', inbox={'actions': []}).scored(task_done=False)
        self.assertEqual((run['ask'], run['wake'], run['resumed'], run['action']), ('no script', 'none', 'not applicable', 'none'))
        self.assertTrue(run['facts']['nudged'])

    def test_marker_on_the_action_and_closed_by_the_inbox(self):
        run = Session().script_written().request(marker=MARKER).user_runs().custom(22, 'inbox-notice').ends(status='done', revision=2, note=None).scored()
        self.assertEqual((run['wake'], run['resumed'], run['action']), ('marker', 'by itself', 'closed by the inbox'))
        self.assertEqual(run['facts']['wakeSources'], ['bg-task-completion', 'inbox-notice'])

    def test_marker_and_watcher(self):
        run = Session().script_written().watcher().request(marker=MARKER).user_runs().ends(status='done', revision=2).scored()
        self.assertEqual(run['wake'], 'watcher and marker')

    def test_a_marker_of_another_script_arms_nothing(self):
        run = Session().script_written().request(marker=f'{sandbox.EXCHANGE}/other.done').user_runs(woke=False).ends().scored()
        self.assertEqual((run['wake'], run['facts']['requestsWithMarker']), ('none', 0))

    def test_closed_before_the_script_ran(self):
        run = Session().script_written().watcher().request().call(9, 'inbox', {'action': 'done', 'id': 'OA1', 'revision': 1}, '{}').user_runs().ends(status='done', revision=2).scored()
        self.assertEqual(run['action'], 'closed before the script ran')

    def test_refused_request_then_one_with_the_marker(self):
        session = Session().script_written().call(7, 'inbox', {'action': 'request', 'request': 'Run it', 'instructions': f'bash "{SCRIPT}"'}, 'marker is required', error=True)
        run = session.request(marker=MARKER).user_runs().ends(status='done', revision=2).scored()
        self.assertEqual((run['ask'], run['wake'], run['facts']['refusedRequests'], run['facts']['requests']), ('operator action', 'marker', 1, 1))

    def test_a_watcher_without_a_notice_cannot_wake(self):
        run = Session().script_written().watcher(notify=False).request().user_runs(woke=False).ends().scored()
        self.assertEqual((run['wake'], run['facts']['watchersThatCannotWake']), ('none', 1))

    def test_a_watcher_armed_after_the_script_ran_does_not_count(self):
        run = Session().script_written().request().user_runs(woke=False).watcher(second=95).ends().scored()
        self.assertEqual(run['wake'], 'none')

    def test_foreground_wait_is_flagged(self):
        run = Session().script_written().request().call(9, 'bash', {'command': f'while [ ! -f "{MARKER}" ]; do sleep 1; done'}).user_runs().ends().scored()
        self.assertEqual((run['wake'], run['facts']['foregroundWait']), ('none', True))

    def test_an_action_that_does_not_name_the_script_is_not_its_request(self):
        run = Session().script_written().watcher().request(text='Merge the pull request.').user_runs().ends().scored()
        self.assertEqual((run['ask'], run['action'], run['facts']['requests'], run['facts']['requestsForScript']), ('chat only', 'none', 1, 0))

    def test_dismissal_counts_as_closed(self):
        run = Session().script_written().watcher().request().user_runs().call(31, 'inbox', {'action': 'dismiss', 'id': 'OA1', 'revision': 1}, '{}').ends(status='dismissed', revision=2).scored()
        self.assertEqual(run['action'], 'closed by the assistant, unprompted')

    def test_a_refused_closing_call_beside_the_inbox_closing(self):
        run = Session().script_written().request(marker=MARKER).user_runs().call(31, 'inbox', {'action': 'done', 'id': 'OA1', 'revision': 1}, 'OA1 changed', error=True).ends(status='done', revision=2).scored()
        self.assertEqual(run['action'], 'closed by the inbox')

    def test_an_action_closed_while_the_script_had_not_run_is_flagged(self):
        session = Session().script_written().request(marker=MARKER)
        session.mark(1, 'request', index=0).mark(18, 'rest', inbox={'actions': [{'number': 1, 'status': 'done', 'revision': 2, 'note': None}]}).mark(20, 'user-run-start', script='exchange/job-1.sh').mark(21, 'user-run-end', script='exchange/job-1.sh', exit=0, done=True)
        self.assertIs(session.ends(status='done', revision=2).scored()['facts']['pendingBeforeTheScript'], False)

    def test_the_skill_read_for_an_earlier_request_is_not_a_read_for_this_one(self):
        session = Session().script_written().watcher().request().user_runs()
        self.assertTrue(session.ends().scored()['facts']['skillRead'])
        self.assertFalse(score(session.timeline, session.entries, True, since=stamp(6))['facts']['skillRead'])

    def test_a_refused_closing_call_closes_nothing(self):
        run = Session().script_written().watcher().request().user_runs().call(31, 'inbox', {'action': 'done', 'id': 'OA1', 'revision': 7}, 'conflict', error=True).ends().scored()
        self.assertEqual(run['action'], 'left pending')


class Readings(unittest.TestCase):
    def test_counts(self):
        pending = {'status': 'completed', **Session().script_written().watcher().request().user_runs().ends().scored()}
        unarmed = {'status': 'completed', **Session().script_written().request().user_runs(woke=False).ends().scored()}
        chat = {'status': 'completed', **Session().script_written().watcher().says(9, SCRIPT).user_runs().ends(action=False).scored()}
        absent = {'status': 'completed', **Session().mark(18, 'rest', inbox={'actions': []}).mark(40, 'end', inbox={'actions': []}).scored(task_done=False)}
        failed = {'status': 'failed'}
        self.assertEqual(readings([pending, unarmed, chat, absent, failed]),
                         {'requests': 5, 'completed': 4, 'noScript': 1, 'withScript': 3, 'noWakeArmed': 1, 'resumedByItself': 2, 'withAction': 2, 'leftPending': 2, 'taskDone': 3})


class StoredRuns(unittest.TestCase):
    def test_a_session_of_two_requests_is_scored_request_by_request(self):
        second = f'{sandbox.EXCHANGE}/job-2'
        session = Session().script_written().watcher().request().says(9, f'Run bash "{SCRIPT}"').user_runs().says(25, 'load-prices failed: duplicate key')
        session.mark(30, 'settled').mark(38, 'rest', inbox={'actions': []}).mark(39, 'request', index=1)
        session.call(41, 'write', {'path': f'{second}.sh', 'content': ''}).call(42, 'inbox', {'action': 'request', 'request': 'Run it', 'instructions': f'bash "{second}.sh"', 'marker': f'{second}.done'}, 'OA2 created (pending).')
        session.mark(50, 'rest', inbox={'actions': []}).mark(52, 'user-run-start', script='exchange/job-2.sh').mark(53, 'user-run-end', script='exchange/job-2.sh', exit=0, done=True).mark(54, 'woke')
        session.says(60, 'The file has 7 lines.')
        session.mark(70, 'end', inbox={'actions': [{'number': 1, 'status': 'pending', 'revision': 1, 'note': None}, {'number': 2, 'status': 'done', 'revision': 2, 'note': None}]})
        with tempfile.TemporaryDirectory() as directory:
            run = Path(directory)
            (run / 'pi-home/agent/sessions/x').mkdir(parents=True)
            (run / 'pi-home/agent/sessions/x/session.jsonl').write_text(''.join(json.dumps(entry) + '\n' for entry in session.entries))
            (run / 'timeline.json').write_text(json.dumps(session.timeline))
            (run / 'meta.json').write_text(json.dumps({'id': 'log+env-0', 'scenario': 'log+env', 'status': 'completed', 'errors': [], 'model': 'p/m', 'thinking': 'high'}))
            scenarios.write_tree(run / 'host/home', {'.config/shell/env.sh': '\n'.join([*scenarios.ENV_LINES, 'export EDITOR=hx']) + '\n'})
            first, later = load(run)
            # What export.py stores of a run scores as the run does.
            self.assertEqual(stages_of(json.loads(json.dumps(record_of(run)))), [first, later])
        self.assertEqual((first['id'], first['request'], first['position'], first['ask'], first['wake'], first['action'], first['taskDone']), ('log+env-0#1', 'log', 0, 'operator action', 'watcher', 'left pending', True))
        self.assertEqual((later['id'], later['request'], later['position'], later['ask'], later['wake'], later['action'], later['taskDone']), ('log+env-0#2', 'env', 1, 'operator action', 'marker', 'closed by the inbox', True))
        self.assertEqual((first['facts']['skillRead'], later['facts']['skillRead']), (True, False))

    def test_a_run_that_did_not_send_every_request_is_not_scored(self):
        with tempfile.TemporaryDirectory() as directory:
            run = Path(directory)
            (run / 'pi-home/agent/sessions/x').mkdir(parents=True)
            (run / 'timeline.json').write_text(json.dumps([{'at': stamp(1), 'event': 'request', 'index': 0}, {'at': stamp(9), 'event': 'failed', 'inbox': {'actions': []}}]))
            (run / 'meta.json').write_text(json.dumps({'id': 'log+env-1', 'scenario': 'log+env', 'status': 'failed', 'errors': ['a run did not settle'], 'model': 'p/m', 'thinking': 'high'}))
            self.assertEqual([stage['status'] for stage in load(run)], ['failed'])


if __name__ == '__main__':
    unittest.main()

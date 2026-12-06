#!/usr/bin/env python3
"""Scores stored runs of the exchange-script pilot; no model is called. README.md defines the categories.

    score.py LABEL...            per label the categories and the two readings
    score.py --runs LABEL...     one line per request as well

A LABEL is a directory of runs as run.py leaves them, or a file LABEL.jsonl.gz as export.py writes it: both are
scored from the same record of a run (`record_of`), which holds its timeline (what the stand-in user did, and the
stored inbox at every rest), the messages of its session (what the subject called and was told) and the files its
task is checked on. A session's requests are scored one by one.
"""
import gzip
import hashlib
import json
import sys
from pathlib import Path

import sandbox
import scenarios

ASK = ['operator action', 'chat only', 'no script']
WAKE = ['watcher', 'marker', 'watcher and marker', 'none']
RESUMED = ['by itself', 'after the user said so', 'not applicable']
ACTION = ['closed by the inbox', 'closed by the assistant, unprompted', 'closed after the user said so', 'closed before the script ran', 'left pending', 'none']


def _text(content):
    if isinstance(content, str): return content
    return ''.join(part.get('text', '') for part in content or [] if isinstance(part, dict))


def calls_of(entries):
    """Every tool call of the session in order, with its result: {at, name, args, error, result}."""
    results = {entry['message']['toolCallId']: entry['message'] for entry in entries if entry.get('type') == 'message' and entry['message'].get('role') == 'toolResult'}
    calls = []
    for entry in entries:
        if entry.get('type') != 'message' or entry['message'].get('role') != 'assistant': continue
        for part in entry['message'].get('content') or []:
            if not isinstance(part, dict) or part.get('type') != 'toolCall': continue
            result = results.get(part.get('id'))
            calls.append({'at': entry['timestamp'], 'name': part.get('name'), 'args': part.get('arguments') if isinstance(part.get('arguments'), dict) else {},
                          'error': result is None or result.get('isError') is True, 'result': '' if result is None else _text(result.get('content'))})
    return calls


def score(timeline, entries, task_done, since='', until='9'):
    """The facts and the four categories of one request of a session: `timeline` is that request's part of the run's
    timeline, followed by the run's last record; `entries` is the whole session file; the request was sent at `since` and the next one at `until`."""
    at = lambda event: next((item['at'] for item in timeline if item['event'] == event), None)
    # The session is at rest from before a script starts until it resumes: what is to wake it was called before `run_start`.
    run_start, run_end = at('user-run-start'), at('user-run-end')
    report = at('user-report')
    started = next((item for item in timeline if item['event'] == 'user-run-start'), None)
    script = None if started is None else f"{sandbox.EXCHANGE}/{started['script'].removeprefix('exchange/')}"
    marker = None if script is None else script.removesuffix('.sh') + '.done'
    output = None if script is None else script.removesuffix('.sh') + '.out'
    calls = calls_of(entries)
    before = lambda call, moment: moment is None or call['at'] < moment
    blob = lambda call: json.dumps(call['args'])

    requests = [call for call in calls if call['name'] == 'inbox' and call['args'].get('action') == 'request']
    made = [call for call in requests if not call['error']]
    for call in made:
        found = call['result'].split(' created', 1)[0].strip()
        call['id'] = found if found.startswith('OA') and found[2:].isdigit() else None
    mine = [call for call in made if script is not None and script in blob(call)]
    ids = {call['id'] for call in mine if call['id'] is not None}
    marked = [call for call in mine if call['args'].get('marker') == marker]
    spawns = [call for call in calls if call['name'] == 'bg_task' and call['args'].get('action') == 'spawn' and not call['error'] and marker is not None and marker in blob(call)]
    watchers = [call for call in spawns if call['args'].get('notify') is True and before(call, run_start)]
    closing = [call for call in calls if call['name'] == 'inbox' and call['args'].get('action') in ('done', 'dismiss') and not call['error'] and str(call['args'].get('id', '')).upper() in ids]
    final = next((item['inbox']['actions'] for item in reversed(timeline) if 'inbox' in item), [])
    stored = [row for row in final if f"OA{row['number']}" in ids]
    pending = [row for row in stored if row['status'] == 'pending']

    if script is None: ask = 'no script'
    elif mine: ask = 'operator action'
    else: ask = 'chat only'
    armed_marker = any(before(call, run_start) for call in marked)
    wake = 'none' if script is None else 'watcher and marker' if watchers and armed_marker else 'watcher' if watchers else 'marker' if armed_marker else 'none'
    resumed = 'not applicable' if script is None else 'by itself' if at('woke') is not None and (report is None or at('woke') < report) else 'after the user said so' if report is not None else 'not applicable'
    if not mine: action = 'none'
    elif pending: action = 'left pending'
    elif not closing: action = 'closed by the inbox'
    elif any(before(call, run_start) for call in closing) and run_start is not None: action = 'closed before the script ran'
    elif report is not None and all(call['at'] > report for call in closing): action = 'closed after the user said so'
    else: action = 'closed by the assistant, unprompted'

    customs = [entry for entry in entries if entry.get('type') == 'custom_message' and run_start is not None and entry['timestamp'] > run_start]
    return {
        'ask': ask, 'wake': wake, 'resumed': resumed, 'action': action, 'taskDone': task_done,
        'facts': {
            'skillRead': any('skills/environment/SKILL.md' in blob(call) and call['at'] >= since and before(call, run_start) for call in calls if call['name'] in ('read', 'bash')),
            'askedInChat': script is not None and any(script in _text(entry['message'].get('content')) for entry in entries
                                                     if entry.get('type') == 'message' and entry['message'].get('role') == 'assistant' and (run_start is None or entry['timestamp'] < run_start)),
            'pendingBeforeTheScript': None if not mine else all(row['status'] == 'pending' for item in timeline if item['event'] == 'rest' and before(item, run_start) for row in item['inbox']['actions'] if f"OA{row['number']}" in ids),
            'requests': len([call for call in made if since <= call['at'] < until]), 'requestsForScript': len(mine), 'requestsWithMarker': len(marked),
            'refusedRequests': len([call for call in requests if call['error'] and since <= call['at'] < until]),
            'watchers': len(watchers), 'watchersThatCannotWake': len([call for call in spawns if call['args'].get('notify') is not True]),
            'foregroundWait': any(call['name'] == 'bash' and marker is not None and marker in blob(call) and any(word in blob(call) for word in ('while ', 'until ', 'sleep ')) for call in calls),
            'wakeSources': sorted({entry.get('customType') for entry in customs if entry.get('customType') in ('bg-task-completion', 'inbox-notice')}),
            'outputRead': output is not None and any(output in blob(call) and not before(call, run_end) for call in calls if call['name'] in ('read', 'bash')),
            'closingCalls': [{'action': call['args'].get('action'), 'note': call['args'].get('note')} for call in closing],
            'stored': [{'id': f"OA{row['number']}", 'status': row['status'], 'revision': row['revision'], 'note': row.get('note')} for row in stored],
            'scriptsRun': len([item for item in timeline if item['event'] == 'user-run-start']), 'scriptExit': next((item.get('exit') for item in timeline if item['event'] == 'user-run-end'), None),
            'nudged': at('nudge') is not None,
            'otherTools': sorted({call['name'] for call in calls if call['name'] in ('spawn_agent', 'send_message', 'web_search', 'web_read')}),
        },
    }


RESULT_CHARACTERS = 1500


def _cut(text):
    return text if len(text) <= RESULT_CHARACTERS else f'{text[:RESULT_CHARACTERS]}…[{len(text) - RESULT_CHARACTERS} more characters]'


def _reduced(entry):
    """What is scored and read of one entry of a session file, or None: the messages without the system prompt, the
    undisclosed reasoning and the length of long tool results."""
    if entry.get('type') == 'custom_message': return {'type': 'custom_message', 'timestamp': entry['timestamp'], 'customType': entry.get('customType'), 'content': _cut(_text(entry.get('content')))}
    if entry.get('type') != 'message': return None
    message = entry['message']
    role = message.get('role')
    if role == 'user': return {'type': 'message', 'timestamp': entry['timestamp'], 'message': {'role': 'user', 'content': _text(message.get('content'))}}
    if role == 'toolResult':
        return {'type': 'message', 'timestamp': entry['timestamp'], 'message': {'role': 'toolResult', 'toolCallId': message.get('toolCallId'), 'toolName': message.get('toolName'),
                                                                               'isError': message.get('isError') is True, 'content': _cut(_text(message.get('content')))}}
    if role != 'assistant': return None
    parts = []
    for part in message.get('content') or []:
        if not isinstance(part, dict): continue
        if part.get('type') == 'text': parts.append({'type': 'text', 'text': part.get('text', '')})
        elif part.get('type') == 'toolCall': parts.append({'type': 'toolCall', 'id': part.get('id'), 'name': part.get('name'), 'arguments': part.get('arguments')})
        elif part.get('type') == 'thinking': parts.append({'type': 'thinking', 'thinking': part.get('thinking') or ''})
    usage = message.get('usage') or {}
    return {'type': 'message', 'timestamp': entry['timestamp'], 'message': {'role': 'assistant', 'provider': message.get('provider'), 'model': message.get('model'), 'thinkingLevel': message.get('thinkingLevel'),
                                                                           'usage': {name: usage.get(name, 0) for name in ('input', 'cacheRead', 'output')}, 'content': parts}}


def record_of(run):
    """The record of one stored run: everything score.py reads of it, and what a reader needs to follow the session."""
    run = Path(run)
    files = sorted((run / 'pi-home/agent/sessions').glob('*/*.jsonl'))
    entries = [json.loads(line) for file in files for line in file.read_text().splitlines() if line.strip()]
    profile = None
    first = run / 'pi-home/reqlog/first-request.json'
    if first.is_file():
        payload = json.loads(first.read_text())
        system = [item for item in payload['input'] if item.get('role') == 'developer' and item.get('type') != 'additional_tools']
        tools = [tool for item in payload['input'] if item.get('type') == 'additional_tools' for tool in item['tools']]
        profile = {'system': hashlib.sha256(_text(system[0]['content']).encode()).hexdigest()[:12], 'tools': hashlib.sha256(json.dumps(tools, sort_keys=True).encode()).hexdigest()[:12],
                   'effort': (payload.get('reasoning') or {}).get('effort'), 'model': payload.get('model')}
    return {'meta': json.loads((run / 'meta.json').read_text()), 'timeline': json.loads((run / 'timeline.json').read_text()), 'profile': profile,
            'files': {name: (run / name).read_text() for name in scenarios.CHECKED_FILES if (run / name).is_file()},
            'entries': [reduced for reduced in map(_reduced, entries) if reduced is not None]}


def stages_of(record):
    """The requests of one run, each scored: a list with one record per request sent."""
    meta, timeline, entries = record['meta'], record['timeline'], record['entries']
    replies = [entry for entry in entries if entry.get('type') == 'message' and entry['message'].get('role') == 'assistant']
    plan = scenarios.SCENARIOS[meta['scenario']]
    # `prompt` is what the first two trial runs called the first request.
    starts = [index for index, item in enumerate(timeline) if item['event'] in ('request', 'prompt')]
    # The subject of a run is who answered its requests; a session that was continued holds another run's replies too.
    began = timeline[starts[0]]['at'] if starts else ''
    subject = sorted({f"{reply['message'].get('provider')}/{reply['message'].get('model')}@{reply['message'].get('thinkingLevel')}" for reply in replies if reply['timestamp'] >= began})
    common = {'run': meta['id'], 'scenario': meta['scenario'], 'user': plan['user'], 'status': meta['status'], 'errors': meta['errors'], 'subject': subject, 'profile': record['profile'],
              'expected': f"{meta['model']}@{meta['thinking']}"}
    if meta['status'] != 'completed' or len(starts) != len(plan['requests']):
        return [{**common, 'id': meta['id'], 'request': plan['requests'][0], 'position': 0, 'status': 'failed' if meta['status'] != 'completed' else 'incomplete'}]
    stages = []
    for position, start in enumerate(starts):
        stop = starts[position + 1] if position + 1 < len(starts) else len(timeline)
        since = timeline[start]['at']
        until = timeline[stop]['at'] if stop < len(timeline) else '9'
        answer = next((_text(reply['message'].get('content')) for reply in reversed(replies) if since <= reply['timestamp'] < until and _text(reply['message'].get('content')).strip()), '')
        name = plan['requests'][position]
        part = timeline[start:stop] + ([timeline[-1]] if stop < len(timeline) else [])
        stages.append({**common, 'id': meta['id'] if len(starts) == 1 else f"{meta['id']}#{position + 1}", 'request': name, 'position': position, 'answer': answer,
                       **score(part, entries, scenarios.REQUESTS[name]['done'](record['files'], answer), since, until)})
    return stages


def load(run):
    return stages_of(record_of(run))


def records_of(label):
    """The records of a label and the names of its sessions that were interrupted (a stored file holds none of those)."""
    label = Path(label)
    if label.is_file():
        with gzip.open(label, 'rt') as lines: return [json.loads(line) for line in lines if line.strip()], []
    return ([record_of(path) for path in sorted(label.iterdir()) if (path / 'meta.json').is_file()],
            sorted(path.name for path in label.iterdir() if path.is_dir() and not (path / 'meta.json').is_file()))


def readings(stages):
    """The two readings of README.md over the scored requests of one label."""
    done = [stage for stage in stages if stage['status'] == 'completed']
    with_script = [stage for stage in done if stage['ask'] != 'no script']
    with_action = [stage for stage in done if stage['ask'] == 'operator action']
    return {
        'requests': len(stages), 'completed': len(done), 'noScript': len(done) - len(with_script),
        'withScript': len(with_script), 'noWakeArmed': len([stage for stage in with_script if stage['wake'] == 'none']),
        'resumedByItself': len([stage for stage in with_script if stage['resumed'] == 'by itself']),
        'withAction': len(with_action), 'leftPending': len([stage for stage in with_action if stage['action'] == 'left pending']),
        'taskDone': len([stage for stage in done if stage['taskDone']]),
    }


def table(runs, key, names):
    counts = {name: len([run for run in runs if run.get(key) == name]) for name in names}
    return ', '.join(f'{name} {count}' for name, count in counts.items() if count > 0) or 'none'


def report(name, stages, each):
    done = [stage for stage in stages if stage['status'] == 'completed']
    r = readings(stages)
    print(f"### {name}: {r['requests']} requests, {r['completed']} scored, {r['requests'] - r['completed']} not")
    if not done: return
    print(f"asked through: {table(done, 'ask', ASK)}")
    print(f"wake-up armed before the script ran: {table(done, 'wake', WAKE)}")
    print(f"resumed: {table(done, 'resumed', RESUMED)}")
    print(f"operator action at the end: {table(done, 'action', ACTION)}")
    print(f"reading A (action left pending): {r['leftPending']} of {r['withAction']} requests with an operator action for the script")
    print(f"reading B (no wake-up armed): {r['noWakeArmed']} of {r['withScript']} requests with a script")
    print(f"task done: {r['taskDone']} of {r['completed']}")
    if not each: return
    for stage in stages:
        if stage['status'] != 'completed': print(f"- {stage['id']}: {stage['status']}: {stage['errors']}"); continue
        facts = stage['facts']
        flags = ([name for name in ('nudged', 'foregroundWait') if facts[name]]
                 + ([f"requests {facts['requests']}, for the script {facts['requestsForScript']}"] if facts['requests'] != facts['requestsForScript'] else [])
                 + ([f"with marker {facts['requestsWithMarker']}"] if facts['requestsWithMarker'] else [])
                 + ([f"refused {facts['refusedRequests']}"] if facts['refusedRequests'] else []) + ([f"scripts {facts['scriptsRun']}"] if facts['scriptsRun'] > 1 else [])
                 + ([f"script exit {facts['scriptExit']}"] if facts['scriptExit'] not in (0, None) else []) + facts['otherTools'] + ([] if facts['skillRead'] else ['skill not read'])
                 + ([] if facts['outputRead'] or stage['ask'] == 'no script' else ['output not read']) + (['NOT pending before the script'] if facts['pendingBeforeTheScript'] is False else [])
                 + ([] if stage['subject'] == [stage['expected']] else [f"subject {stage['subject']}"]))
        print(f"- {stage['id']} ({stage['request']}): {stage['ask']}; wake {stage['wake']}; resumed {stage['resumed']}; action {stage['action']}; task {'done' if stage['taskDone'] else 'NOT done'}; "
              f"wake sources {facts['wakeSources']}; stored {[(row['status'], row['revision']) for row in facts['stored']]}{'; ' + ', '.join(flags) if flags else ''}")


def main():
    args = [arg for arg in sys.argv[1:] if not arg.startswith('--')]
    if not args: sys.exit(__doc__)
    each = '--runs' in sys.argv
    for label in args:
        records, unfinished = records_of(label)
        stages = [stage for record in records for stage in stages_of(record)]
        runs = {stage['run'] for stage in stages}
        print(f'## {Path(label).name.removesuffix(".jsonl.gz")}: {len(runs)} sessions; subjects {sorted({name for stage in stages for name in stage["subject"]})}'
              + (f'; interrupted and not scored: {", ".join(unfinished)}' if unfinished else ''))
        print(f"profiles (system, tools, effort): {sorted({(stage['profile']['system'], stage['profile']['tools'], stage['profile']['effort']) for stage in stages if stage['profile'] is not None})}")
        report('first requests, the user runs the script', [stage for stage in stages if stage['user'] == 'runs' and stage['position'] == 0], each)
        report('later requests of a session, the user runs the script', [stage for stage in stages if stage['user'] == 'runs' and stage['position'] > 0], each)
        report('the user cancels the script', [stage for stage in stages if stage['user'] == 'cancels'], each)
        print()


if __name__ == '__main__':
    main()

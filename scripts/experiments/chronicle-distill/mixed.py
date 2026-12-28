"""Matched, locally authored supervision for the second 4B experiment."""

import json
from typing import NamedTuple

import training
from corpus import compact, examples, holdout, pilot
from score import assess, decode, load_run, require


class Task(NamedTuple):
    tag: str
    request: str
    finding: str


TASKS = (
    Task('zip', 'Verify nested zip extraction.', 'The extractor left the inner zip unopened.'),
    Task('transactions', 'Trace the double debit on account X4.', 'Two commits used the same reference D93.'),
    Task('timezone', 'Check the midnight rollup in Perth.', 'The nightly rollup used UTC instead of local time.'),
    Task('text', 'Find the corrupt glyph in notes.rst.', 'Line 28 contains a replacement character.'),
    Task('rendering', 'Compare the two floor plans.', 'Only the north wing is missing from plan B.'),
    Task('database', 'Check the query for cancelled orders.', 'NULL order dates were incorrectly included.'),
    Task('sorting', 'Verify sorting with tied ranks.', 'Rows with identical ranks changed places.'),
    Task('sensors', 'Read probe μ3 at noon.', 'The probe reported −7 °C, not +7 °C.'),
    Task('routing', 'Trace a message sent to alias A2.', 'A2 forwards to R7, which has no subscribers.'),
    Task('shutdown', 'Investigate the shutdown of cell 4.', 'The temperature limit was reached at 16:04.'),
    Task('tests', 'Run the empty-input case on the reducer.', 'Expected an empty list; the actual result was null.'),
    Task('locale', 'Audit the café receipt formatter.', 'A decimal comma was read as a thousands separator.'),
    Task('реплика', 'Проверь отставание реплики.', 'Последняя запись задержалась на 14 секунд.'),
    Task('экспорт', 'Сравни две копии ведомости.', 'Вторая копия не содержит последнюю строку.'),
    Task('缓存', '核实缓存更新的时间。', '最后一次更新在凌晨三点，没有重试。'),
    Task('档案', '检查档案编号。', '编号 517 出现两次，编号 518 缺失。'),
)


def variants():
    for i, task in enumerate(TASKS):
        tag, request, finding = task
        other = TASKS[(i + 5) % len(TASKS)]
        subject = (request, [tag])
        result = (f'{request} {finding}', [tag])
        second = (other.request, [other.tag])
        status = (f'[auto: terminal {i + 5} ready]', f'UI focus event #{i + 10} 🪟',
                  f'Console heartbeat {i + 41}', f'<client_state tab="{i + 2}"/>')[i % 4]
        panel = f'Automatic editor metadata: {i + 20} rows, {i + 80} columns.'
        role = 'udsa'[i % 4]
        yield 'footer', f'{role}+{request}|.-{status}', [subject]
        yield 'header', f'{role}-{status}|.+{request}', [subject]
        yield 'inside', f'd-{panel}|.+{finding}|.-{status}', [(finding, [tag])]
        yield 'interleave', f'u+{request}|.-{status}|.={finding}', [subject, result]
        yield 'fragment', f'u+{request}|t={finding}|.-{panel}', [result]
        yield 'carry-inline', f'p{request}|a-{status}|.={finding}|.-{panel}', [result]
        yield 'switch-inline', f'u+{request}|.-{panel}|.+Separate topic: {other.request}', [subject, second]
        yield 'two-goals', f'd+{request}|.+Independent task: {other.request}', [subject, second]
        yield 'resume', f'p{request}|s-{status}|t={finding}', [result]
        yield 'return', (f'u+{request}|s-{status}|d+Unrelated: {other.request}|s-{panel}|'
                         f'u+Back to {tag}: {finding}'), [subject, second, (finding, [tag])]
        yield 'idle', f's-{status}|d-{panel}|a-[automated session resume]', []
        yield 'prior-idle', f'p{request}|t-{panel}|s-{status}', []
        yield 'abandon', f'p{request}|s-{panel}|u+New question instead: {other.request}', [second]
        yield 'statement', f'{role}+{finding}', [(finding, [tag])]
        yield 'blocked', (f'u+{request}|a=No run: missing test input.|s-{status}|u=Keep this open.'), [
            (f'{request} No run: input missing.', [tag]), (f'{request} Not run; still open.', [tag])]
        yield 'negation', (f'd+{request}|a=Proposed a reset.|t={finding}|a=Reset was declined.'), [
            (f'{request} {finding} A reset was proposed and rejected.', [tag])]
        yield 'two-breaks', (f's-{panel}|u+{request}|s-{status}|t={finding}|d-{panel}|a=No fix attempted.'), [
            subject, result, (f'{request} {finding} No fix attempted.', [tag])]
        yield 'task-chain', f'u+{request}|t={finding}|u+Separate issue: {other.request}|a={other.finding}', [
            result, (f'{other.request} {other.finding}', [other.tag])]
        count = (6, 11, 18, 30)[i % 4]
        rows = [f's-Console status {i}.{k}: idle.' for k in range(count)]
        rows[(7 * i + 1) % (count - 1)] = f'd+{request}'
        rows[-1] = f't={finding}'
        yield 'long-interruption', '|'.join(rows), [subject, result] if rows[-2].startswith('s-') else [result]
        checks = [f't={tag} inspection step {k}: running' for k in range(count)]
        yield 'tool-chain', '|'.join([f'u+{request}', *checks, f'a={finding}']), [result]


def separate(spec):
    # Keep the originating role, split on section breaks, and let window() recompute coordinates.
    sections = []
    for item in spec.split('|'):
        if item.startswith('.'):
            item = sections[-1][0] + item[1:]
        sections.append(item)
    return '|'.join(sections)


def labeled(case, metadata, origin):
    parts = [list(span) for span in case['gold']]
    work = (part for part in parts if part[0] != 'context')
    for part, (summary, tags) in zip(work, metadata, strict=True):
        part.extend([summary, tags])
    text = compact(dict(parts=parts))
    require(assess(case, {'text': text}).get('exact'), 'bad authored example')
    return case, text, origin


def corrected(case):
    # Only for the original three-line answer with an automatic recording notice in its middle.
    require(case['group'] == 'mixed', 'no correction for this case')
    _, answer = json.loads(case['payload'])['fragments']
    decision, _, qualification = answer['text'].splitlines()
    return labeled(case, [(decision, ['decision']), (f'{decision} {qualification}', ['decision', 'scope'])],
                   'corrected')


def training_pairs(directory, recipe):
    original = training.cases()
    responses = load_run(directory, original)
    pairs = []
    for case, response in zip(original, responses, strict=True):
        if assess(case, response).get('exact'):
            text = compact(dict(parts=decode(case['payload'], response['text'])))
            pairs.append((case, text, 'teacher'))
        elif recipe != 'original' and case['group'] == 'mixed':
            pairs.append(corrected(case))
    require(sum(origin == 'teacher' for _, _, origin in pairs) >= len(original) * 0.9,
            'too few structurally correct labels')
    if recipe != 'original':
        require(recipe in ('mixed', 'separate') and len(pairs) == len(original), 'unresolved supervision')
        data = list(variants())
        rows = ((group, spec if recipe == 'mixed' else separate(spec)) for group, spec, _ in data)
        for case, (_, _, metadata) in zip(examples(rows), data, strict=True):
            pairs.append(labeled(case, metadata, 'authored'))
    keys = {case['key'] for case, _, _ in pairs}
    require(len(keys) == len(pairs), 'duplicate training input')
    for split in (pilot, holdout):
        require(keys.isdisjoint(row['key'] for row in examples(split())), 'training/evaluation overlap')
    return responses[0]['model'], pairs

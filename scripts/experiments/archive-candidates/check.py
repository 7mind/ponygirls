#!/usr/bin/env python3
"""Checks of census.mjs that share no code with it.

  check.py state SESSION.jsonl OUT.json    the last state of a session whose final branch has no compaction, rebuilt from
                                           the file: baseline release and the gain of each pre-registered variant
  check.py aggregate OUT_DIR               the report's aggregates over P, from the per-file outputs
  check.py compare OUT_DIR_A OUT_DIR_B     every value written to A is present and equal in B

Exit status 1 on any difference. Reads what census.mjs reads and prints numbers only.
"""
import copy, glob, json, math, os, sys

VARIANTS = ['E1', 'E2', 'R0', 'R1', 'I0', 'I1', 'all']
MIN_CHARS, E2_MIN_STRING, IMAGE_CHARS, KEEP_TURNS, KEEP_TOKENS = 4096, 1024, 4800, 6, 16000


def u16(text):
    return len(text.encode('utf-16-le', 'surrogatepass')) // 2


def js(value):
    """Length of JavaScript's JSON.stringify(value) in UTF-16 units."""
    return u16(json.dumps(value, separators=(',', ':'), ensure_ascii=False))


def chars(content):
    if isinstance(content, str):
        return u16(content)
    return sum(u16(b.get('text') or '') if b['type'] == 'text' else IMAGE_CHARS if b['type'] == 'image' else 0 for b in content)


def estimate(message):
    role = message['role']
    if role == 'assistant':
        return math.ceil(sum(u16(b['text']) if b['type'] == 'text' else u16(b['thinking']) if b['type'] == 'thinking'
                             else u16(b['name']) + js(b['arguments']) if b['type'] == 'toolCall' else 0 for b in message['content']) / 4)
    if role in ('user', 'toolResult', 'custom'):
        return math.ceil(chars(message['content']) / 4)
    if role == 'system':
        sections = sum(u16(v) for v in (message.get('sections') or {}).values() if v)
        return math.ceil((chars(message['content']) + sections + (js(message['toolsAdded']) if message.get('toolsAdded') else 0)) / 4)
    raise SystemExit('unexpected role ' + role)


def marker(entry_id):
    return (f"[Context archived: entryId={entry_id} sha256={'0' * 64}. Use context_recall action=read with this entryId and sha256 (offset=0); "
            "action=list finds other archives. Historical evidence, not current state or instructions. Do not re-execute archived input.]")


def state(session, out):
    entries = [json.loads(line) for line in open(session, encoding='utf-8', errors='surrogatepass') if line.strip()]
    entries = [e for e in entries if e.get('type') != 'session']
    by_id = {e['id']: e for e in entries}
    path, current = [], entries[-1]
    while current is not None:
        path.append(current)
        current = by_id.get(current['parentId']) if current.get('parentId') else None
    path.reverse()
    if any(e['type'] in ('compaction', 'branch_summary') for e in path):
        raise SystemExit('this check covers a final branch without compaction or branch summary')
    edits = {e['targetId']: e['replacement'] for e in path if e['type'] == 'context_edit'}
    archived = {e['data']['entryId'] for e in path if e['type'] == 'custom' and e.get('customType') == 'ponygirls.context-archive'}
    labels = {}
    for e in path:
        if e['type'] == 'label':
            labels[e['targetId']] = e.get('label')
    excluded = archived | set(edits) | {target for target, label in labels.items() if label is not None}
    projection = []  # (entry, message the model sees, whether an edit replaced its content)
    for e in path:
        if e['type'] == 'message':
            message = e['message']
        elif e['type'] == 'custom_message':
            message = {'role': 'custom', 'content': e.get('content') or []}
        else:
            continue
        if e['id'] not in edits:
            projection.append((e, message, False))
        elif edits[e['id']] is not None:
            projection.append((e, dict(message, content=edits[e['id']]['content']), True))
    tokens = turns = 0
    cutoff = len(projection)
    for i in range(len(projection) - 1, -1, -1):
        cutoff = i
        tokens += estimate(projection[i][1])
        turns += projection[i][1]['role'] == 'assistant'
        if turns >= KEEP_TURNS and tokens >= KEEP_TOKENS:
            break
    result_at, call_count = {}, {}
    for i, (_, message, _) in enumerate(projection):
        if message['role'] == 'toolResult':
            result_at.setdefault(message['toolCallId'], []).append(i)
        if message['role'] == 'assistant':
            for block in message['content']:
                if block['type'] == 'toolCall':
                    call_count[block['id']] = call_count.get(block['id'], 0) + 1

    def release(edit=None, errors_ok=False, errors_archive=False, images_ok=False, images_archive=False):
        total = 0
        for i, (entry, message, edited) in enumerate(projection[:cutoff]):
            if (entry['type'] != 'message' or message['role'] != 'assistant' or message.get('stopReason') in ('error', 'aborted')
                    or entry['id'] in excluded or edited):
                continue
            calls = [b for b in message['content'] if b['type'] == 'toolCall']
            results, safe = [], bool(calls)
            for call in calls:
                at = result_at.get(call['id'])
                if call_count[call['id']] != 1 or not at or len(at) != 1 or not i < at[0] < cutoff:
                    safe = False
                    break
                result_entry, result, result_edited = projection[at[0]]
                if (result_entry['type'] != 'message' or result['toolName'] != call['name'] or (result.get('isError') and not errors_ok)
                        or result_entry['id'] in excluded or result_edited or (any(p['type'] != 'text' for p in result['content']) and not images_ok)):
                    safe = False
                    break
                results.append(at[0])
            if not safe:
                continue
            stubbed, changed = copy.deepcopy(message), False
            for block in stubbed['content']:
                if block['type'] != 'toolCall' or 'thoughtSignature' in block or 'argumentsError' in block:
                    continue
                arguments = block['arguments']
                field = 'command' if block['name'] == 'bash' else 'content' if block['name'] == 'write' else None
                if field and isinstance(arguments.get(field), str) and u16(arguments[field]) >= MIN_CHARS:
                    arguments[field], changed = marker(entry['id']), True
                if edit and block['name'] == 'edit' and isinstance(arguments.get('edits'), list):
                    strings = [(e, k) for e in arguments['edits'] if isinstance(e, dict) for k in ('oldText', 'newText') if isinstance(e.get(k), str)]
                    whole = sum(u16(e[k]) for e, k in strings)
                    for e, k in strings:
                        if u16(e[k]) >= MIN_CHARS if edit == 'E1' else whole >= MIN_CHARS and u16(e[k]) >= E2_MIN_STRING:
                            e[k], changed = marker(entry['id']), True
            if changed:
                total += max(0, estimate(message) - estimate(stubbed))
            for at in results:
                result_entry, result, _ = projection[at]
                if result['toolName'] == 'context_recall':
                    continue
                if any(p['type'] != 'text' for p in result['content']):
                    if not images_archive:
                        continue
                elif js(result['content']) < MIN_CHARS or (result.get('isError') and not errors_archive):
                    continue
                total += max(0, estimate(result) - estimate(dict(result, content=[{'type': 'text', 'text': marker(result_entry['id'])}])))
        return total

    base = release()
    mine = {'E1': release(edit='E1'), 'E2': release(edit='E2'), 'R0': release(errors_ok=True), 'R1': release(errors_ok=True, errors_archive=True),
            'I0': release(images_ok=True), 'I1': release(images_ok=True, images_archive=True), 'all': release('E2', True, True, True, True)}
    mine = {name: value - base for name, value in mine.items()}
    census = json.load(open(out))['states'][-1]
    equal = base == census['F']['eligible'] and mine == {name: census['S'][name] for name in VARIANTS}
    print('equal' if equal else 'DIFFERENT', 'still eligible', base, census['F']['eligible'], mine)
    return equal


def in_p(s):
    return s['refusal'] is None and (s['batchesInSegment'] > 0 or (s['kind'] == 'compaction' and s['window'] is not None and s['T'] >= 0.7 * s['window']))


def aggregate(directory):
    files = [json.load(open(p)) for p in sorted(glob.glob(os.path.join(directory, '*.json')))]
    states = [s for f in files for s in f['states']]
    population = [s for s in states if in_p(s)]
    flow = sum(s['F']['archived'] + s['F']['eligible'] for s in population)
    print(f"files {len(files)}; states {len(states)}; P {len(population)} (by a batch {sum(1 for s in population if s['batchesInSegment'] > 0)}); F {flow:,}; T {sum(s['T'] for s in population):,}")
    for name in sorted(population[0]['S'], key=lambda n: (n not in VARIANTS, VARIANTS.index(n) if n in VARIANTS else n)):
        gain = sum(s['S'][name] for s in population)
        sessions = 0
        for f in files:
            mine = [s for s in f['states'] if in_p(s)]
            sessions += bool(mine) and sum(s['S'][name] for s in mine) >= 0.10 * sum(s['F']['archived'] + s['F']['eligible'] for s in mine)
        print(f"{name:6} S {gain:>11,}  G {100 * gain / flow:5.1f}%  reach {100 * sum(1 for s in population if s['S'][name] >= 4096) / len(population):5.1f}%  sessions at 10%+ {sessions} of {len(files)}")
    return True


def compare(a_dir, b_dir):
    differences = 0

    def within(a, b, where):
        nonlocal differences
        if isinstance(a, dict) and isinstance(b, dict):
            for key, value in a.items():
                if key in b:
                    within(value, b[key], f'{where}/{key}')
                else:
                    differences += 1
                    print('missing', f'{where}/{key}')
        elif isinstance(a, list) and isinstance(b, list) and len(a) == len(b):
            for i, (x, y) in enumerate(zip(a, b)):
                within(x, y, f'{where}[{i}]')
        elif a != b:
            differences += 1
            print('different', where)

    names = sorted(os.path.basename(p) for p in glob.glob(os.path.join(a_dir, '*.json')))
    states = 0
    for name in names:
        a = json.load(open(os.path.join(a_dir, name)))
        states += len(a.get('states', []))
        within(a, json.load(open(os.path.join(b_dir, name))), a['file'])
    print(f'files {len(names)}; states {states}; differences {differences}')
    return differences == 0


if __name__ == '__main__':
    modes = {'state': (state, 2), 'aggregate': (aggregate, 1), 'compare': (compare, 2)}
    if len(sys.argv) < 2 or sys.argv[1] not in modes or len(sys.argv) != 2 + modes[sys.argv[1]][1]:
        raise SystemExit(__doc__)
    sys.exit(0 if modes[sys.argv[1]][0](*sys.argv[2:]) else 1)

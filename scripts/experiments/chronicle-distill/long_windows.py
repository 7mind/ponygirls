"""Deterministic, synthetic multi-window sources. Task ordinals are never sent to the model."""

from dataclasses import dataclass
import random

from corpus import compact
from score import decode, require


FRAGMENT_BYTES = 2048
SOURCE_BYTES = 128 * 1024
ESCAPED_BYTES = 192 * 1024
FRAGMENTS = 64


@dataclass(frozen=True)
class Message:
    role: str
    text: str
    task: int | None


@dataclass(frozen=True)
class Window:
    fragments: list[dict]
    gold: list[list]


def split(messages):
    """Use the same UTF-8 scalar, source JSON and escaped content bounds as ProblemPassages.Source."""
    fragments, gold = [], []
    plain = len(compact({'fragments': []}))
    escaped = len(compact(compact({'fragments': []})))
    active = None
    for pos, msg in enumerate(messages):
        data = msg.text.encode()
        offset = 0
        while offset < len(data):
            end = min(offset + FRAGMENT_BYTES, len(data))
            while end < len(data) and data[end] & 0xC0 == 0x80:
                end -= 1
            text = data[offset:end].decode()
            f = dict(index=len(fragments), messageId=f'm{pos}', messagePosition=pos, role=msg.role,
                     text=text, scalarCount=len(text), lineStarts=[0] + [i+1 for i,c in enumerate(text) if c=='\n'])
            raw = compact(f)
            n = len(raw.encode()) + bool(fragments)
            m = len(compact(raw).encode()) - 2 + bool(fragments)
            if len(fragments) == FRAGMENTS or plain+n > SOURCE_BYTES or escaped+m > ESCAPED_BYTES:
                require(fragments, 'fragment too large')
                yield Window(fragments, gold)
                fragments, gold = [], []
                plain = len(compact({'fragments': []}))
                escaped = len(compact(compact({'fragments': []})))
                continue
            plain += n
            escaped += m
            fragments.append(f)
            offset = end
            kind = 'context' if msg.task is None else 'continue' if msg.task == active else 'new'
            if msg.task is not None:
                active = msg.task
            if gold and ((kind == 'context') == (gold[-1][0] == 'context')) and kind != 'new':
                gold[-1][1] = len(fragments)
            else:
                gold.append([kind, len(fragments), 0])
    if fragments:
        yield Window(fragments, gold)


# Separate templates and subjects for fitting, calibration and evaluation.
FAMILIES = {
    'repro': ('river', 'parcel', 'pixel', 'route'),
    'fit': ('invoice', 'ledger', 'buffer', 'garden', 'playlist', 'label', 'clock', 'sensor'),
    'calibrate': ('tariff', 'mirror', 'color', 'queue'),
    'test': ('receipt', 'bucket', 'harbor', 'thumbnail', 'calendar', 'light', 'valve', 'orbit'),
}


def output(split_name, kind, topic, seed, size):
    rng = random.Random(seed)
    lines = []
    total = 0
    while total < size:
        i = len(lines)
        k, v = rng.randrange(1, 200), rng.randrange(10, 990)
        token = f'{topic}_{k}'
        if split_name == 'test':
            variants = (
                f'2026-02-13 12:{i%60:02}:02 worker[{k}]: replay {topic} rows={v} stage=LINK elapsed={k}ms',
                f'+  val {token} = batch.take({v}).map(_.stripSuffix(";")) // item {i}',
                f'    at packages/{topic}/resolve/Index.kt:{v}: check rejected fixture {k}',
                f'    {{"kind":"{topic}","case":{i},"latency_ms":{v},"item":"{token}"}},',
                f'Assertion {i} for {token}: expected retry count {k}, got {v}.',
                f'    # TODO: change {token} after validation; do not ship rule {v}.',
            )
        else:
            variants = (
                f'[{i:05d}] WARN pool-{k} /jobs/{topic}/part-{v} slow request; span={i} ms',
                f'+    if record.{token} > {v}: return lookup({i}, row["name"])',
                f'  File "src/{topic}/reader_{k}.py", line {v}, in parse_entry_{i}',
                f'{{"path":"/{token}/rows/{i}","before":{v},"after":{k},"ok":false}}',
                f'test_{token}_roundtrip[{i}] FAILED: returned {v}, expected {k}',
                f'-  // Check {token} against limit {v} before continuing with item {i}',
            )
        if kind == 'logs':
            row = variants[0 if i % 4 else 2]
        elif kind == 'diff':
            row = variants[1 if i % 5 else 5]
        elif kind == 'tests':
            row = variants[4 if i % 3 else 3]
        elif kind == 'mixed':
            row = rng.choice(variants)
        else:
            raise ValueError(kind)
        if i % 37 == 0:
            row = f'@@ {topic} / Δ{v} : group {k} — {i} @@'
        lines.append(row + '\n')
        total += len(lines[-1].encode())
    return ''.join(lines)


def session(split_name, index, size, change, role):
    """A task in progress, dense output, optional task switch, then a late correction."""
    topics = FAMILIES[split_name]
    topic = topics[index % len(topics)]
    kind = ('mixed', 'logs', 'diff', 'tests')[index % 4]
    seed = 10000 * tuple(FAMILIES).index(split_name) + index * 10
    goal = f'Investigate why the {topic} import duplicates records after a cancelled batch. Check the last result.'
    if split_name == 'test':
        yield from evaluation_session(index, topic, kind, seed, size, change, role)
        return
    yield Message('user', goal, 1)
    yield Message('assistant', f'I will compare the {topic} trace with the last passing run.', 1)
    yield Message(role, output(split_name, kind, topic, seed, size), 1)
    yield Message('tool', f'{topic}: the last batch was replayed twice, leaving {index+11} extra rows.', 1)
    yield Message('system', 'Automatic terminal notice: input focus restored.', None)
    yield Message('assistant', f'The {topic} duplication was reproduced. No patch has been applied.', 1)
    if change:
        task = 2
        other = ('ferry timetable', 'telescope lens', 'bakery inventory', 'catering cost')[index % 4]
        yield Message('developer' if index % 3 else 'user', f'Separate task: Check the {other} audit for incorrect date formatting.', task)
    else:
        task = 1
        yield Message('user', f'Check the {topic} fix using the second trace as well.', task)
    yield Message('tool', output(split_name, 'mixed', topic, seed+1, size), task)
    yield Message('assistant', 'The second check failed on row 73. The proposed change has not shipped.', task)
    if change:
        yield Message('user', f'Back to the {topic} import: verify the rollback in staging.', 3)
        yield Message('tool', 'Rollback verified in staging; production was not touched.', 3)


def evaluation_session(index, topic, kind, seed, size, change, role):
    """Different surface forms, a result framed as a notification, and independent follow-up requests."""
    alt = ('List the moons of Mars.', 'Проверь, как округляют налог в магазине.',
           'Estimate the water needed for the orchid beds.', '请核对今晚的渡船时刻表。')[index % 4]
    yield Message('system', 'Automatic workspace restore: dock on left, 92 columns.', None)
    yield Message('developer', f'Measure the latency of the {topic} reader and find why it misses its 25 ms target.', 1)
    yield Message(role, output('test', kind, topic, seed, size), 1)
    yield Message('tool', f'[{topic} timing] connected. Round trip: {index + 41} ms; permitted: 25 ms. FAILED.', 1)
    yield Message('assistant', f'The {topic} reader is too slow. I have not changed it.', 1)
    yield Message('system', 'Automatic editor update: toolbar hidden.', None)
    task = 2 if change else 1
    question = alt if change else f'Compare the {topic} trace before and after the cache warms up.'
    yield Message('user', question, task)
    yield Message('tool', output('test', 'mixed', topic, seed+1, size), task)
    yield Message('assistant', 'The second recording was incomplete. The result is unknown.', task)
    if change:
        yield Message('developer', f'Resume the {topic} investigation. Leave the old limit in place.', 3)
        yield Message('assistant', 'The original limit remains in effect.', 3)


def roll(source, parts):
    """Replay accepted compact annotations into the next source’s bounded prior-task fields."""
    fragments = source['fragments']
    previous = source['previous']
    left, start = 0, 0
    accepted = decode(compact(source), compact(dict(parts=parts)))
    for kind, right, end, *metadata in accepted:
        if kind != 'context':
            summary, tags = metadata
            if kind == 'new':
                previous = dict(initialSummary=summary, sourceTail=[], sourceBytes=0)
            tail = list(previous['sourceTail'])
            size = previous['sourceBytes']
            for i in range(left, right + bool(end)):
                f = fragments[i]
                text = f['text'][start if i == left else 0:end if i == right else None]
                tail.append(dict(messageId=f['messageId'], messagePosition=f['messagePosition'], role=f['role'], text=text))
                size += len(text.encode())
            tail = tail[-16:]
            remaining = 4096
            bounded = []
            for entry in reversed(tail):
                raw = entry['text'].encode()
                first = max(len(raw)-remaining, 0)
                while first < len(raw) and raw[first] & 0xC0 == 0x80:
                    first += 1
                if first < len(raw):
                    bounded.append(dict(entry, text=raw[first:].decode()))
                remaining -= len(raw)-first
                if first or remaining == 0:
                    break
            tail = bounded[::-1]
            while len(compact(tail).encode()) > 16 * 1024:
                require(len(tail) > 1, 'source tail exceeds JSON limit')
                tail.pop(0)
            require(tail, 'empty task tail')
            previous = dict(initialSummary=previous['initialSummary'], updatedSummary=summary, tags=tags,
                            sourceBytes=size, omittedPrefixBytes=size-sum(len(e['text'].encode()) for e in tail),
                            sourceTail=tail)
        left, start = right, end
    return previous

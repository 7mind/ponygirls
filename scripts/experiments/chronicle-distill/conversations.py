"""Disjoint multi-turn workloads for compact views. All inputs are synthetic."""

from corpus import compact
from long_windows import Message, output, split


TRAINING = (
    ('reports', 'Recheck the weekly totals in the sales reports.', 'The totals diverge after row 32.'),
    ('monitor', 'Why is the watchdog exiting after boot?', 'A dependency is still unavailable.'),
    ('store', 'Find the corrupt payload in the object store.', 'One record has a truncated header.'),
    ('grammar', 'Diagnose the failure of the expression grammar.', 'The rule for parentheses is ambiguous.'),
    ('prices', 'Which tax introduced the discrepancy on the price page?', 'The VAT rounding order changed.'),
    ('bridge', 'Check the timeout budget in the streaming bridge.', 'A reconnect resets the deadline.'),
    ('roster', 'List missing entries in the volunteer register.', 'Only the last contributor is absent.'),
    ('estuary', 'Measure the tide gauge drift since last July.', 'The difference was 17 millimetres.'),
    ('driver', 'Is the graphics driver safe to upgrade?', 'Two rendering tests are still failing.'),
    ('library', 'Compare the library catalogue to the new inventory.', 'Thirty books have duplicate labels.'),
    ('склад', 'Найди ошибку сортировки на складе.', 'Стеллажи сортируются как строки.'),
    ('地图', '查清地图上的车站为什么消失了。', '坐标转换使用了错误的单位。'),
)


def training_sessions():
    for i in range(64):
        subject, goal, result = TRAINING[i % len(TRAINING)]
        topic, other, outcome = TRAINING[(i + 5) % len(TRAINING)]
        start = 'developer' if i % 3 == 0 else 'user'
        size = (6200, 3300, 13200, 8900)[(i // 2) % 4]
        role = 'tool' if i % 4 else 'assistant'
        messages = [Message(start, goal, 1)]
        for n in range(5 + (i % 5)):
            if n == 3:
                messages.append(Message('system', 'Automatic terminal state: idle; no selection.', None))
                question = other if i % 2 else f'Double-check the {subject} result on a cold machine.'
                messages.append(Message('user', question, 2 if i % 2 else 1))
            switch = n >= 3 and i % 2
            task = 2 if switch else 1
            name = topic if switch else subject
            if n > 0 and n % 2:
                messages.append(Message('assistant', f'I will review the {name} evidence in the next run.', task))
            contents = output('fit', ('logs', 'tests', 'diff', 'mixed')[(i+n) % 4], name, i*23+n+10313, size)
            messages.append(Message(role if n % 3 else 'tool', contents, task))
        last = 2 if i % 2 else 1
        messages.append(Message('assistant', outcome if last == 2 else result, last))
        if i % 2:
            messages.append(Message('developer', f'Back to {subject}: {goal}', 3))
            messages.append(Message('tool', result, 3))
        else:
            messages.append(Message('user', f'Can the {subject} issue happen on the previous build?', 1))
        yield messages


# Unrelated subjects and output formats, fixed before running the serving candidates.
PROBES = (
    ('compiler', 'Show which translation unit makes the build exceed its time limit.', 'Check the film archive for missing reels.'),
    ('forecast', 'Reconcile the hourly prediction with station reports.', 'Translate the lunch menu to Italian.'),
    ('iceberg', 'Find the deleted partitions in the data lake.', 'How far is the observatory from the pier?'),
    ('cameras', 'Inspect the camera frames for tearing during slow pans.', 'Review the duplicate bus fares.'),
    ('packing', 'Why does carton validation stop at order 614?', 'Explain the solar eclipse.'),
    ('hints', 'Audit the hinting pass on Cyrillic fonts.', 'Find duplicate receipts in the cashier export.'),
    ('events', 'Trace the consumer that reads the same event twice.', 'Compare the northern and southern rainfall data.'),
    ('engine', 'Check valve timing after the last engine calibration.', 'List changes in the spreadsheet formulas.'),
    ('записи', 'Сравни порядок записей после переноса.', 'Проверь стоимость доставки.'),
    ('温度', '检查温度探头的传输延迟。', '列出今天停开的列车。'),
)


def probe_output(topic, index, block, size):
    buf = []
    total = 0
    line = 0
    while total < size:
        k = line + 19 * block + 101 * index
        text = (
            f'@@ -{k},8 +{k+1},13 @@ component::{topic}::{block}',
            f'-  if (state[{k % 59}].stale()) return retry();  // do not fail',
            f'+  CHECK_EQ({k % 29}, source[{k}].read_count) << "unexpected row";',
            f'    at runner.{topic}.Stage_{k % 13}(stage.rs:{k+2}): expected 1, got 2',
            f'    {k:06} | WARNING: validation exceeded quota, attempt={block}',
            compact(dict(seq=k, state='PENDING', action='Review the new task', ref=topic)),
            f'2026-03-11T09:{k % 60:02}:43Z step {k}: moving to worker {k % 6}, pid={k+1024}',
            f'// Sample request {k}: replace the old table and print the plans.',
            f'  result[{k % 4}] = {topic}.scan({k}, preserve = true)  // 遅延',
            f' ✔ test #{k} passes; uncached samples: {k % 7}; ratio=0.{k % 73}',
        )[(line + block * 3) % 10] + '\n'
        buf.append(text)
        total += len(text.encode())
        line += 1
    return ''.join(buf)


def probes():
    for i, (topic, goal, change) in enumerate(PROBES):
        messages = [Message('user' if i % 3 else 'developer', goal, 1)]
        task = 1
        for block in range(16):
            if block in (3, 10):
                messages.append(Message('system', 'Client status: window attached; focus restored.', None))
            if block == 5:
                if i % 2:
                    messages.append(Message('user', 'Does the same problem occur if the cache is disabled?', task))
                else:
                    task = 2
                    messages.append(Message('user', change, task))
            if block == 11 and task == 2:
                task = 3
                messages.append(Message('developer', f'Returning to {topic}. {goal}', task))
            if block % 3 == 0:
                messages.append(Message('assistant', 'I will inspect another batch before drawing a conclusion.', task))
            length = (2540, 6120, 11920, 21800)[(block+i) % 4]
            text = probe_output(topic if task != 2 else f'sample-{i}', i, block, length)
            messages.append(Message('assistant' if block % 4 == 2 else 'tool', text, task))
        messages.append(Message('assistant', 'The trace is incomplete. No correction has been applied.', task))
        yield i, list(split(messages))

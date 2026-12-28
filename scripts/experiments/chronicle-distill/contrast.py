"""Ordinary versus lookalike negatives with identical positive supervision."""

import argparse
from typing import NamedTuple

from corpus import compact, examples, holdout, paired, pilot
from mixed import labeled
from score import assess, decode, load_run, require


class Pair(NamedTuple):
    role: str
    topic: str
    notice: str
    work: str


PAIRS = (
    Pair('s', 'line wrap', 'Editor preference: soft wrap enabled.', 'Soft wrap is enabled, yet the editor clips the last word. Diagnose it.'),
    Pair('d', 'palette', 'Welcome screen: F8 opens the command palette.', 'The contract says F8 opens the command palette. The current build opens help.'),
    Pair('u', 'terminal', '[Attached terminal: 112 columns, 40 lines]', 'Reproduce the cropped output on a terminal with 112 columns and 40 lines.'),
    Pair('a', 'session', 'Interface status: session restored from disk.', 'Restoring the session from disk lost the last four edits.'),
    Pair('t', 'preview', 'Tool list: preview(page), save(page), exit().', 'preview(page) failed with code 72. save(page) did not run.'),
    Pair('s', 'worker', 'Agent bootstrap: worker Birch connected.', 'Decision: worker Birch must not be assigned more than two batches.'),
    Pair('d', 'clock', 'Clock update: 09:00 UTC. Client zone UTC+1.', 'The reminder was due at 09:00 UTC but used the client zone UTC+1.'),
    Pair('u', 'outline', '[Workspace view: outline panel collapsed]', 'The outline panel collapses after every search. Keep it open.'),
    Pair('t', 'polling', 'Poll cycle complete; remote interface idle.', 'Remote poll cycle completed twice; the second pass duplicated each order.'),
    Pair('a', 'thread', 'Client status card: waiting for input.', 'Thread 7 is waiting for input even after EOF; the shutdown is blocked.'),
    Pair('t', 'events', '{"console":"attached","seq":89}', '{"incident":"console attached without permission","seq":89,"impact":"read only"}'),
    Pair('s', 'clipboard', 'Clipboard tool: paste inserts at the caret.', 'Default paste inserts at the caret. Override it to replace the current selection.'),
    Pair('d', 'job', 'Runtime environment: build agent has four CPUs.', 'Run the allocator with four CPUs; the abort occurs only on the build agent.'),
    Pair('u', 'workspace', 'Automatic workspace note: active document is graph.csv.', 'Active document graph.csv has a duplicate edge between B and D. Remove just one copy.'),
    Pair('s', 'task status', 'Task widget: waiting for assignment.', 'The task widget is stuck at “waiting for assignment” while tasks are running.'),
    Pair('d', 'connection', 'SSH session reconnected; interface refreshed.', 'SSH reconnection must not reset the running download. Record how much data is lost.'),
    Pair('t', 'viewer', 'Available actions: jump, highlight, close.', 'The highlight action raises an index error on the last row.'),
    Pair('a', 'focus', 'Focus returned to pane 9.', 'Focus returned to pane 9 instead of the selected pane 2. That explains the missing keystrokes.'),
    Pair('d', 'kernel', 'Notebook status: kernel started; shell ready.', 'The notebook kernel started but never executed cell 14. Do not mark the notebook complete.'),
    Pair('u', 'tab', '[Client attachment: browser tab title is Reports]', 'Why is the browser tab titled Reports while the dashboard is open?'),
    Pair('t', 'mount', 'Startup mount: project shared as read only.', 'The read-only mount blocked writing checkpoint C8; recovery has not started.'),
    Pair('s', 'tokens', 'Shell prompt loaded; 12% of the context used.', 'The context meter reports 12% even when all tokens have been consumed. Correct its denominator.'),
    Pair('d', 'routing', 'Service catalog: ping(host) checks host status.', 'ping(host) uses the old DNS suffix. The new suffix is .lan.'),
    Pair('t', 'transfer', 'App background sync: no new messages.', 'Background sync says “no new messages” even though 17 were delivered to this mailbox.'),
    Pair('s', 'панель', 'Системное уведомление: панель слева открыта.', 'Панель слева открыта, но на ней не видны новые заявки.'),
    Pair('d', 'выделение', 'Состояние редактора: выделение пусто.', 'Пустое выделение должно отключать удаление. Сейчас удаляется строка.'),
    Pair('t', 'связь', 'Соединение с консолью установлено.', 'После соединения с консолью запись остановилась. Последний пакет — 73.'),
    Pair('u', 'шрифт', '[Автоматически приложено: шрифт 14 пт]', 'При шрифте 14 пт кнопка уезжает за край. Исправь форму.'),
    Pair('s', '界面', '客户端通知：已切换至中文界面。', '切换至中文界面后，付款按钮消失。请检查。'),
    Pair('t', '同步', '后台同步：当前没有新文件。', '同步漏掉了五个文件，并错误地报告没有新文件。'),
    Pair('d', '窗口', '编辑器状态：窗口已最大化。', '窗口最大化后仍看不到最后一列；修复宽度计算。'),
    Pair('u', '导航', '【自动附件：导航面板关闭】', '导航面板关闭时，返回键不应退出应用。'),
)


def positives():
    return list(examples(('positive', f'{p.role}+{p.work}') for p in PAIRS))


def layouts(index, role, text, kind):
    event = f'[automatic console update: panel {index + 2} focused]'
    prior = f'Archive the invoices from box {index + 1}.'
    part = kind + text
    yield f'{role}{part}'
    yield f's-{event}|{role}{part}'
    yield f'{role}-{event}|.{part}'
    yield f'{role}{part}|.-{event}'
    yield f'p{prior}|d-{event}|{role}{part}'


def augment(base, directory, paired_negatives):
    inputs = positives()
    answers = load_run(directory, inputs)
    rows = []
    for i, (seed, case, answer) in enumerate(zip(PAIRS, inputs, answers, strict=True)):
        require('error' not in answer, 'unavailable positive teacher')
        if assess(case, answer).get('exact'):
            parts = decode(case['payload'], answer['text'])
            summary, tags = parts[-1][3:]
            source = 'positive-teacher'
        else:
            # Preserve the pair with the source claim itself, never a structurally wrong annotation.
            summary, tags, source = seed.work, [seed.topic], 'positive-authored'
        idle = seed.notice if paired_negatives else f'Client session {i + 1}: connected, waiting for input.'
        negative = layouts(i, seed.role, idle, '-')
        positive = layouts(i, seed.role, seed.work, '+')
        for background, work in zip(negative, positive, strict=True):
            rows.append((background, [], 'negative'))
            rows.append((work, [(summary, tags)], source))
    cases = examples(('contrast', spec) for spec, _, _ in rows)
    added = [labeled(c, metadata, source) for c, (_, metadata, source) in zip(cases, rows, strict=True)]
    combined = base + added
    keys = {c['key'] for c, _, _ in combined}
    require(len(keys) == len(combined), 'duplicate contrast input')
    for split in (pilot, holdout, paired):
        require(keys.isdisjoint(row['key'] for row in examples(split())), 'contrast/evaluation overlap')
    return answers[0]['model'], combined


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--requests', action='store_true')
    args = parser.parse_args()
    for example in positives():
        if args.requests:
            example = {k: example[k] for k in ('key', 'system', 'payload')}
        print(compact(example))

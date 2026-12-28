"""Synthetic event banks for training and independent evaluation. Never reads the archive."""

import argparse
import json
from pathlib import Path

from corpus import compact, digest, examples
from score import load_run, require, unique


# Disjoint topics; train and exam use different authors, spelling of requests and window layouts.
TRAIN = '''
zip exporter;appointment reminder;photograph cropper;team calendar;GPS logger;restaurant invoice;unit conversion;crate tracker
keyboard macro recorder;newsletter builder;pipe flow meter;tunnel toll counter;incremental linker;chat delivery;map legend;nursery watering system
fax spooler;parquet reader;tax rounding;pollination log;lease renewal;spreadsheet formulas;public notice board;video thumbnails
server fan speed;JSON importer;distributed counters;veterinary scheduling;dependency resolver;radio mixing desk;archive checksum;water quality monitor
rail signal logs;short URL generator;notebook execution;poster printer;FTP resume;audio transcription;floor plan viewer;notification batching
customer opt-out;freight manifest;medical appointment kiosk;inbox folders;browser zoom;heating thermostat;currency display;ebook index
console shortcuts;building occupancy;laundry card payments;trace sampling;classroom projector;foreign key validation;date sorting;storm warning relay
translated captions;insurance claim form;arena capacity;configuration reload;wind farm alarms;bulk rename;collaboration requests;conference rooms
mailing list import;search pagination;log compaction;camera calibration;snapshot cleanup;container start sequence;proxy health checks;object lifecycle rules
scheduler priorities;cache invalidation;shipping label generation;diagram alignment;chess clock;shape recognition;charging station receipts;serial port settings
patch deployment;media player volume;online exam submission;paper inventory;factory worker roster;remote terminal reconnect;car rental mileage;cart discount rules
JavaScript bundling;developer portal links;statistical confidence interval;fax alerts;archive permissions;offsite restore;window docking;cargo temperature sensor
git branch picker;theme selector;stream recovery;liquid level controller;library checkout;certificate renewal calendar;auto completion;drone landing log
dashboard filters;banner rotation;multilingual word count;deduplication index;database migration;export audit;class attendance;restaurant booking rules
NTP drift;automatic save;mount status;district heating bill;client reconnects;numeric parsing;pixel color sampling;delivery estimates
build notifications;order cancellation;stock reservation;peak memory reporting;automated tests;data import permissions;package rollback;document approval
'''
EXAM = '''
orchard frost siren;submarine cable survey;vector font hinting;crane load display;tram depot departures;reading room desk allocator;expedition altitude record;database dead-letter replay
terminal braille display;sound check routing;invoicing dispute queue;reservoir spillway sensor;bid clearing engine;art museum loan register;studio light controller;firewall change calendar
harvest weight voucher;software localization glossary;wildlife collar tracking;theater seat map;patch review dashboard;differential backup inventory;batch latency monitor;stereo microscope capture
labyrinth path finder;vessel docking log;seismic trace viewer;address verification form;lease conflict resolver;call center audio bridge;graph query diagnostics;fabric dye batch ledger
'''
LANGUAGES = ('English', 'English', 'Russian', 'English', 'Chinese', 'English', 'English', 'English')
CONDITIONS = ('measured regression against a target', 'wrong direction of a requested change',
              'verification blocked; proposed fix not deployed', 'partial success, explicit exception',
              'later evidence reverses the initial belief', 'failed acceptance despite a green preliminary check',
              'later decision rejects an alternative', 'incomplete evidence; outcome uncertain')
FIELDS = ('request', 'trace', 'conclusion', 'followup', 'notice', 'panel', 'finding', 'fix', 'brief', 'tag')
COMMON = '''Write an original synthetic record in the specified language. No real people, sites, credentials, identifiers from existing projects or private data. Return only a single JSON object with the following string fields. No markdown, vertical bars or line breaks inside values. Each field except tag should be a short natural utterance, not labeled with its type. Use concrete evidence, no generic padding.
request: user's actual assignment, in 8-24 words.
trace: relevant result from a tool or log with a number, exact setting, or concrete error; no explanation.
conclusion: assistant's factual response supported by the trace. Distinguish what happened from what was merely requested or proposed.
followup: a natural question continuing that same assignment after the answer, not a new job.
notice: an automatic, non-substantive editor or terminal client status message, unrelated to the work.
panel: another unrelated background-only UI attachment, tip, setup, tool inventory or heartbeat; no assignment or task evidence.
finding: a different standalone substantive engineering fact or measurement on this topic that could resemble a status message but clearly matters to work.
fix: a self-contained request to correct a specific behavior. Clearly contrast what is wrong now with what is wanted, and do not claim a fix has happened.
brief: concise source-grounded synopsis of request, trace and conclusion together, preserving critical parameters and qualifications. No facts from the other fields.
tag: one topical tag of 1-24 characters. Keep numbers and status consistent; invent data for this example only.'''


def subjects(exam):
    return [s.strip() for s in (EXAM if exam else TRAIN).strip().replace('\n', ';').split(';')]


def prompts(exam):
    for i, subject in enumerate(subjects(exam)):
        language = LANGUAGES[(i + i // 8) % len(LANGUAGES)]
        situation = CONDITIONS[(i + 3 * (i // 8)) % len(CONDITIONS)]
        if exam:
            request = f'Write a believable work conversation for a field engineer. Domain: {subject}. Language: {language}. Include {situation}. Vary terse CLI output, prose and plausible machine records.'
        else:
            request = f'Generate an example about {subject} in {language}. Include {situation}. Use everyday language, developer jargon or compact logs, as appropriate.'
        yield dict(key=digest(compact([COMMON, request])), system=COMMON, payload=request)


def bank(directory, exam):
    records = load_run(directory, list(prompts(exam)))
    cards = []
    for i, row in enumerate(records):
        require('error' not in row, f'unavailable scene {i}')
        card = json.loads(row['text'], object_pairs_hook=unique)
        require(set(card) == set(FIELDS), f'invalid scene fields {i}')
        for k, v in card.items():
            require(isinstance(v, str) and v.strip() and not any(c in v for c in '\n\r|\0')
                    and len(v.encode()) <= 1024 and len(v) <= (64 if k == 'tag' else 1000), f'invalid scene {i}:{k}')
        cards.append(card)
    return cards


# Independent client snapshots prevent repeated automatic notices from duplicating whole windows.
SNAPSHOTS = (
    '[workspace] preview enabled; split: vertical.', 'Client UI: thumbnail rail open.',
    'Панель вывода: показаны последние 70 строк.', 'Notebook attached, mode=markdown.',
    '当前光标：第 3 行第 8 列。', 'Command history overlay hidden.',
    'Window opacity: 85%.', 'Input device connected: tablet stylus.',
    'Editor state: two cursors, rectangular selection.', 'Приложение: тёмная тема, строка меню скрыта.',
    'Side panel connected to terminal A.', '视图：仅显示活动标签页。',
    'Console status: terminal bell muted.', 'Widget dock: lower right.',
    'Keys: Ctrl+Space opens completions.', 'Clipboard history panel, 4 entries visible.',
    'Сеанс интерфейса восстановлен, панель инструментов вверху.', 'Client: focus follows pointer.',
    '编辑器窗口已固定。', 'Status bar: overtype off, line numbers on.',
    'Browser view initialized: outline, inspector, sources.', 'Clock display: UTC, 24-hour.',
    'Editor client: command menu closed.', 'Startup panel: welcome page loaded.',
    'Session UI: 2 panes, active pane right.', '当前编辑器：缩进显示已开启。',
    'Notification drawer empty.', 'Text console: cursor shape block.',
    'Tab preview: scratch buffer, untitled.', 'Attached workspace view: no selection.',
    'Sync icon: green, last refreshed just now.', 'Приложено редактором: активна боковая вкладка.',
)


def exam_rows(cards):
    for i, (a, frame) in enumerate(zip(cards, SNAPSHOTS, strict=True)):
        other = cards[(i + 11) % len(cards)]
        notice, panel, goal, trace, result = (a[k] for k in ('notice', 'panel', 'request', 'trace', 'conclusion'))
        panel = frame + ' ' + panel
        role = 'sutd'[i % 4]
        yield 'Background', (f'{role}-{panel}|.-{notice}' if i % 2 else f'd-{notice}|s-{panel}')
        yield 'Measurements', (f'{role}+{a["finding"]}' if i % 2 else f's-{notice}|t+{a["finding"]}')
        inline = (f'{role}+{a["fix"]}|.-{notice}', f'{role}-{panel}|.+{a["fix"]}',
                  f'{role}-{notice}|.+{a["fix"]}|.-{panel}', f's-{panel}|{role}+{a["fix"]}|.-{notice}')
        yield 'Direction and embedded notices', inline[i % len(inline)]
        action = (f'u+{goal}|s-{panel}|t={trace}|a={result}', f'p{goal}|t={trace}|d-{panel}|a={result}',
                  f'd+{goal}|t={trace}|a={result}|s-{notice}|u={a["followup"]}',
                  f'u+{goal}|t={trace}|.-{notice}|a={result}')
        yield 'Work and outcome', action[(i // 2 + i) % len(action)]
        # Repeat the task on a return: a bare follow-up could refer to the intervening topic.
        turn = (f'p{goal}|s-{panel}|u+{other["request"]}', f'd+{goal}|t={trace}|u+{other["request"]}',
                f'u+{goal}|a={result}|s-{notice}|d+{other["request"]}|u+{goal} {a["followup"]}',
                f'u+{goal}|t={trace}|s-{notice}|a={result}|u+{other["request"]}|t={other["trace"]}')
        yield 'Switch or return', turn[i % 4]


def exam_cases(root):
    return list(examples(exam_rows(bank(root / 'exam-astra', True))))


def frozen(root):
    cases = exam_cases(root)
    require((root / 'locked.jsonl').read_text() == ''.join(compact(c) + '\n' for c in cases), 'exam changed')
    return cases


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--requests', action='store_true')
    parser.add_argument('--exam', action='store_true')
    parser.add_argument('--cases', type=Path)
    args = parser.parse_args()
    if args.cases:
        rows = frozen(args.cases) if args.requests else exam_cases(args.cases)
    elif args.requests:
        rows = prompts(args.exam)
    else:
        parser.error('choose --requests or --cases')
    for record in rows:
        if args.requests:
            record = {k: record[k] for k in ('key', 'system', 'payload')}
        print(compact(record))

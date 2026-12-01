#!/usr/bin/env python3
"""Question: by which settings can a profile of the user, or a session of the server, make the server answer the
engine's statements otherwise than they are written, or write its blocks otherwise; and does a value sent with the
statement replace the profile's?

The engine of shared/clickhouse-runtime read a slot by an aggregate, one row whatever the slot holds. With
`empty_result_for_aggregation_by_empty_set = 1` in a profile an empty slot answers no row, and the read is asked again
without end (third review of the engine, ADV-2). This looks for every setting of that kind.

Phases (one per run; a run takes one to five minutes):
  reads   every setting of system.settings that the engine did not send at 9829b1f7, at other values (a Bool toggled; a
          number as 0, 1 and 2; an enumeration at each of its values; chosen values of chosen free-text settings; the
          three format settings at every format the server knows), added to each read of the engine. Each answer is
          compared with the answer without the setting, and read as the engine's reader reads it.
  writes  the same settings added to a commit of 40 row versions, to another unit's block under the same token, to a
          staged INSERT sent twice and to a registration: what the tables hold afterwards.
  ddl     the same settings added to the engine's three CREATE TABLE statements: what the server created.
  sent    users whose settings profile holds a found setting at another value: the statements as the engine sent them at
          9829b1f7, and with the settings it sends since (chengine.SENT_SINCE and the two lists beside it).

Expected of the scans: the settings named in EXPECTED and no other. Expected of `sent`: with the settings sent, every
answer and every table as on a server without such a profile, except for `filter`, which no request replaces.
Like experiment 19 it takes its server from the fixture of the implementation:
  python3 nix/tests/with-owned-clickhouse.py python3 docs/drafts/20261130-1730-clickhouse-storage-design/21_profile_settings.py reads
"""
import collections
import concurrent.futures
import json
import re
import sys
import time
import uuid

import chengine as ch

PHASE = sys.argv[1] if len(sys.argv) == 2 else ''
if PHASE not in ('reads', 'writes', 'ddl', 'sent'): sys.exit(__doc__)
WORKERS = 8
# What the engine sent itself with every statement at 9829b1f7: a profile's value of these never reached a statement.
ENGINE_EVERY = {'database', 'max_execution_time', 'async_insert'} | set(ch.OVERFLOW)
# Settings of a commit and of a staged INSERT at 9829b1f7.
ENGINE_INSERT = {'insert_deduplication_token', 'insert_deduplicate', 'max_threads', 'max_insert_threads'}
NUMERIC = {'UInt64', 'Int64', 'Int32', 'UInt32', 'Float', 'Double', 'NonZeroUInt64', 'UInt64Auto', 'DoubleAuto', 'FloatAuto', 'MaxThreads', 'Milliseconds', 'Seconds', 'BoolAuto'}
FREE = {'String', 'Map', 'Char', 'URI', 'Timezone'}
CHOSEN = {
    'filter': ['0', '1'], 'select': ['1 AS x', '*'], 'order': ['1 DESC'], 'sort': ['-1'], 'limit': ['1', '-1', '0.5'], 'offset': ['1', '-1', '0.5'],
    'additional_result_filter': ['0', '1'], 'additional_table_filters': ["{'control':'0'}", "{'control':'1'}"], 'default_format': ['TSV'],
    'compression': ['gz', 'zstd', 'none'], 'framing_output_format': ['EventStream', 'JSONEachPacketBase64', 'JSONEachPacketString'],
    'http_response_headers': ["{'X-Other':'1'}"], 'implicit_table_at_top_level': ['control'],
    'compatibility': ['25.8', '25.1', '24.8', '24.1', '23.8', '23.3', '22.8', '22.3', '21.8', '20.8'], 'session_timezone': ['Asia/Tokyo', 'America/New_York'],
    'count_distinct_implementation': ['uniq'], 'bool_true_representation': ['yes'], 'bool_false_representation': ['no'],
    'force_data_skipping_indexes': ['body_text'], 'ignore_data_skipping_indexes': ['body_text'], 'log_comment': ['x'], 'workload': ['other'],
    'default_view_definer': ['CURRENT_USER'], 'format_csv_delimiter': [';'],
}
# What the scans are expected to find on 26.10.4.207.
EXPECTED = {
    'reads': {'additional_result_filter', 'additional_table_filters', 'aggregate_functions_null_for_empty', 'compression', 'empty_result_for_aggregation_by_empty_set', 'filter',
              'format', 'framing_output_format', 'implicit_table_at_top_level', 'limit', 'offset', 'order', 'output_format', 'output_format_json_array_of_rows',
              'run_query_in_background', 'select', 'sort'},
    'spelling': {'compatibility', 'output_format_json_quote_64bit_integers'},
    'writes': {'deduplicate_insert', 'format', 'framing_output_format', 'input_format', 'run_query_in_background'},
    'ddl': {'data_type_default_nullable', 'framing_output_format', 'run_query_in_background'},
}


def pairs():
    """(setting, value) for every setting the engine did not send; and the settings left out, with the reason."""
    rows = [json.loads(line) for line in ch.run('default', "SELECT name, type, default, is_obsolete FROM system.settings ORDER BY name FORMAT JSONEachRow").text().splitlines()]
    formats = [json.loads(line) for line in ch.run('default', "SELECT name, is_input, is_output FROM system.formats ORDER BY name FORMAT JSONEachRow").text().splitlines()]
    chosen = dict(CHOSEN, format=[row['name'] for row in formats], input_format=[row['name'] for row in formats if row['is_input']],
                  output_format=[row['name'] for row in formats if row['is_output']])
    found, obsolete, sent, unscanned = [], [], [], []
    for row in rows:
        name, kind, default = row['name'], row['type'], row['default']
        if row['is_obsolete']: obsolete.append(name)
        elif name in ENGINE_EVERY: sent.append(name)
        else:
            if name in chosen: values = chosen[name]
            elif kind == 'Bool': values = ['0' if default == '1' else '1']
            elif kind in NUMERIC: values = ['0', '1', '2']
            elif kind in FREE: values = None
            else:
                # An enumeration: the server names its values when it refuses another.
                listed = re.search(r"Must be one of \[(.*?)\]", ch.run('default', 'SELECT 1', settings=[(name, 'no-such-value-0')]).text())
                values = re.findall(r"'([^']*)'", listed.group(1)) if listed else None
            if values is None: unscanned.append(name)
            else: found += [(name, value) for value in values if value != default]
    print(f'{len(rows)} settings in system.settings: {len(obsolete)} obsolete, {len(sent)} sent by the engine with every statement at 9829b1f7, '
          f'{len(unscanned)} of free text without a chosen value; {len({name for name, _ in found})} settings at {len(found)} (setting, value) pairs', flush=True)
    print('not scanned (free text): ' + ', '.join(unscanned))
    return found


def attempt(function):
    try: return function()
    except OSError: return None


class Unreadable(Exception):
    pass


def whole(value):
    if isinstance(value, bool): raise Unreadable('not whole')
    if isinstance(value, int) and -2**63 <= value < 2**63: return value
    if isinstance(value, str):
        try: return int(value)
        except ValueError: raise Unreadable('not whole')
    raise Unreadable('not whole')


def text(value):
    if not isinstance(value, str): raise Unreadable('not text')
    return value


def array(of):
    def read(value):
        if not isinstance(value, list): raise Unreadable('not an array')
        return [of(item) for item in value]
    return read


def column(row, name, read):
    if name not in row: raise Unreadable('column absent')
    return read(row[name])


def one(rows):
    if len(rows) != 1: raise Unreadable(f'{len(rows)} rows where one row is the answer')
    return rows[0]


def record(row, **columns): return [column(row, name, read) for name, read in columns.items()]


ROW = dict(key=text, body=text, s1=text, s2=text, n1=whole, n2=whole, t1=whole, a1=array(text), a2=array(text))
POINT_ROW = lambda rows: [record(row, deleted=whole, **ROW) for row in rows][:1]
RANGE_ROWS = lambda rows: [record(row, **ROW) for row in rows]
STAGED_ROWS = lambda rows: [record(row, ordinal=whole, chunk_id=text, body=text) for row in rows]
CHAIN = lambda rows: record(one(rows), slots=array(whole), prevs=array(whole))
# What the engine's reader makes of the rows of each read (Units.scala at 9829b1f7): the clock is left out.
READERS = {
    'opening read: head and stamp': lambda rows: record(one(rows), head=whole, stamp=whole)[:1],
    'stamp of the close': lambda rows: record(one(rows), stamp=whole)[:0],
    'slot read, a held slot': lambda rows: record(one(rows), holders=array(text)),
    'slot read, an empty slot': lambda rows: record(one(rows), holders=array(text)),
    'chain page, three headers': CHAIN, 'chain page, a full page of two': CHAIN, 'chain page, no header': CHAIN,
    'point read, found': POINT_ROW, 'point read, deleted': POINT_ROW, 'point read, no row': POINT_ROW,
    'range read': RANGE_ROWS, 'range read with own rows': RANGE_ROWS, 'range read, no row': RANGE_ROWS,
    'staged read': STAGED_ROWS, 'staged read, no row': STAGED_ROWS,
    "adapter's statement: count, sum, groupArray": lambda rows: [record(row, items=whole, total=whole, keys=array(text)) for row in rows],
    "adapter's statement: aggregates over no row": lambda rows: [record(row, items=whole, total=whole, last=text, keys=array(text)) for row in rows],
    "adapter's statement with own rows": lambda rows: [record(row, key=text, body=text, n1=whole, t1=whole, a1=array(text)) for row in rows],
    "adapter's statement over staged rows": lambda rows: [record(row, source=text, chunks=whole) for row in rows],
}


def read_as_engine(label, answer):
    """('lost' | 'error' | 'unreadable' | 'read', detail): as ClickHouseClient and the statement's reader take an answer."""
    if answer is None: return 'lost', ''
    if not answer.acknowledged(): return 'error', answer.told()
    try:
        rows = []
        for line in answer.text().splitlines():
            if not line: continue
            try: row = json.loads(line)
            except ValueError: raise Unreadable('not JSON')
            if not isinstance(row, dict): raise Unreadable('not an object')
            rows.append(row)
        return 'read', json.dumps(READERS[label](rows), ensure_ascii=False)
    except Unreadable as reason: return 'unreadable', str(reason)


def scan_reads(found):
    database = ch.fresh_database()
    try:
        statements = ch.reads(ch.prepare(database))
        baseline = {}
        for label, arguments in statements:
            answer = ch.run(database, **arguments)
            baseline[label] = ch.normal(answer.text()), read_as_engine(label, answer)
            assert baseline[label][1][0] == 'read', (label, baseline[label])

        def one_pair(pair):
            name, value = pair
            outcome = {}
            for label, arguments in statements:
                if name in {key for key, _ in arguments.get('settings', ())}: continue  # the statement sends it itself
                answer = attempt(lambda: ch.run(database, **dict(arguments, settings=list(arguments.get('settings', ())) + [(name, value)])))
                kind, detail = read_as_engine(label, answer)
                if kind == 'read' and ch.normal(answer.text()) == baseline[label][0]: continue
                if kind == 'read': outcome[label] = ('spelling' if detail == baseline[label][1][1] else 'other values', ch.normal(answer.text())[:100])
                else: outcome[label] = (kind, detail if kind != 'unreadable' else detail + ': ' + ch.normal(answer.text())[:80])
            return name, value, outcome

        with concurrent.futures.ThreadPoolExecutor(WORKERS) as pool: results = list(pool.map(one_pair, found))
    finally:
        ch.drop_database(database)
    worst = collections.defaultdict(lambda: collections.defaultdict(list))
    for name, value, outcome in results:
        kinds = collections.Counter(entry[0] for entry in outcome.values())
        for kind in ('other values', 'unreadable', 'spelling', 'lost', 'error'):
            if kinds[kind]:
                example = next((label, entry[1]) for label, entry in outcome.items() if entry[0] == kind)
                worst[kind][name].append((value, dict(kinds), example))
                break
    print(f'{len(statements)} reads; of {len(results)} pairs {sum(1 for _, _, outcome in results if not outcome)} change no answer')
    for kind, title in (('other values', 'a 200 that the engine reads as other values'), ('unreadable', 'a 200 that the engine cannot read (a pair is counted once, by its gravest answer)'),
                        ('spelling', 'a 200 spelled otherwise that the engine reads as the same values')):
        print(f'\n## {title}: {len(worst[kind])} settings')
        for name, values in sorted(worst[kind].items()):
            value, kinds, (label, body) = values[0]
            more = f' (and {len(values) - 1} other values)' if len(values) > 1 else ''
            print(f'- {name} = {value}{more}: ' + ', '.join(f'{count} {what}' for what, count in kinds.items()) + f'; {label}: {ascii(body)}')
    errors = sorted(set(worst['error']) - set(worst['other values']) - set(worst['unreadable']) - set(worst['spelling']))
    print(f"\n## only the server's error (no 200 changed): {len(errors)} settings; lost answers: {sorted(worst['lost'])}")
    changed = (set(worst['other values']) | set(worst['unreadable'])), set(worst['spelling']) - set(worst['other values']) - set(worst['unreadable'])
    return changed[0] == EXPECTED['reads'] and changed[1] == EXPECTED['spelling'] and not worst['lost'], f"reads {sorted(changed[0] ^ EXPECTED['reads'])}, spelling {sorted(changed[1] ^ EXPECTED['spelling'])}"


ODD = 'a\u0000b"c\\d\ne\tf\rg\'h é😀 \u4e2d'
DIGEST = ("SELECT count() AS rows, uniqExact(_block_number) AS blocks, arraySort(groupUniqArray(commit_id)) AS commits, toString(sum(cityHash64(kind, if(kind = 'commit', '', key), deleted, body, "
          "s1, s2, n1, n2, toUnixTimestamp64Micro(t1), a1, a2, prev, void, writer, toUnixTimestamp64Milli(issued_at), toUnixTimestamp64Milli(valid_until)))) AS digest "
          "FROM control WHERE seq = {seq:UInt64} FORMAT JSONEachRow")
STAGED_DIGEST = "SELECT count() AS rows, toString(sum(cityHash64(namespace, source, ordinal, chunk_id, body))) AS digest FROM head_chunks WHERE stage = {stage:String} FORMAT JSONEachRow"
KNOWN = "SELECT joinGet('incarnation', 'ok', {session:String}) AS ok FORMAT JSONEachRow"


def unit(slot, stamp, commit_id):
    """A unit as the engine sends it: a header and 39 row versions of several shapes."""
    def line(kind, key, index):
        return {'seq': slot, 'kind': kind, 'key': key, 'deleted': int(index % 7 == 0), 'body': ODD * (index % 3), 's1': 'true' if index % 2 else '1.5', 's2': '',
                'n1': -2**63 if index == 1 else index, 'n2': 2**63 - 1 if index == 2 else -index, 't1': '%010d.%06d' % (1767225600 + index, index),
                'a1': ['x', ODD, ''] if index % 4 == 0 else [], 'a2': [], 'commit_id': commit_id, 'prev': 0, 'void': 0, 'writer': 'w', 'issued_at': ch.instant(stamp),
                'valid_until': ch.instant(ch.FOREVER)}
    return ch.lines(dict(line('commit', ch.slot_key(slot), 3), deleted=0, body=''), *[line('item', f'key-{index:02d}', index) for index in range(39)])


def scan_writes(found):
    database = ch.fresh_database()
    try:
        for statement in (ch.INCARNATION, ch.control(database, stale=3600), ch.STAGED): assert ch.run(database, statement).acknowledged()
        assert ch.run(database, ch.REGISTER, rows=ch.lines({'session': 'w', 'ok': 1})).acknowledged()
        stamp = ch.now(database)

        def state(text, parameters):
            # What a table holds afterwards, read without the setting; asked again while the server fails the read.
            for _ in range(20):
                answer = attempt(lambda: ch.run(database, text, parameters=parameters))
                if answer is not None and answer.acknowledged(): return json.loads(answer.text())
                time.sleep(0.5)
            return 'not read'

        def told(answer):
            return 'lost' if answer is None else answer.told() + (' with a body' if answer.acknowledged() and answer.body else '')

        def write(slot, extra):
            """A unit and another unit's block under the same token; a staged INSERT and the same delivered again under its
            token; a registration. For each: the answers, and what the table holds afterwards."""
            stage = f'stage-{slot}'
            commits = [told(attempt(lambda: ch.run(database, ch.COMMIT, ch.commit_settings(slot) + extra, rows=unit(slot, stamp, 'first'))))]
            # Right after the answer: an acknowledged block is there.
            at_once = attempt(lambda: ch.run(database, DIGEST, parameters=[('seq', str(slot))]))
            late = commits[0] == '200' and at_once is not None and at_once.acknowledged() and json.loads(at_once.text())['rows'] == 0
            commits.append(told(attempt(lambda: ch.run(database, ch.COMMIT, ch.commit_settings(slot) + extra, rows=unit(slot, stamp, 'second')))))
            staged = [told(attempt(lambda: ch.run(database, ch.STAGE, ch.stage_settings(stage) + extra, rows=ch.staged_rows(stage, 5)))) for _ in range(2)]
            registered = [told(attempt(lambda: ch.run(database, ch.REGISTER, extra, rows=ch.lines({'session': f'session-{slot}', 'ok': 1}))))]
            return {'commit': (commits, dict(state(DIGEST, [('seq', str(slot))]), late=late)), 'staged': (staged, state(STAGED_DIGEST, [('stage', stage)])),
                    'registration': (registered, state(KNOWN, [('session', f'session-{slot}')]))}

        expected = write(1, [])
        whole = {kind: held for kind, (_, held) in expected.items()}
        assert all(answers == ['200'] * len(answers) for answers, _ in expected.values()) and whole['commit']['rows'] == 40 and whole['commit']['commits'] == ['first'], expected
        print('without a setting:', json.dumps(expected))
        assert not whole['commit']['late']
        nothing = {'commit': dict(whole['commit'], rows=0, blocks=0, commits=[], digest='0'), 'staged': {'rows': 0, 'digest': '0'}, 'registration': {'ok': 0}}

        def judge(kind, answers, held):
            """'' when the statements were answered and the table is as without the setting; 'refused' when the server
            failed them and wrote nothing of them; else what went otherwise."""
            if kind == 'commit' and held.get('late'): return 'acknowledged before it was written'
            if kind == 'commit' and answers[0] != '200' and answers[1] == '200': right = dict(whole[kind], commits=['second'])  # the first was refused, the second took the slot
            else: right = whole[kind] if any(answer.startswith('200') for answer in answers) else nothing[kind]
            if held != right: return 'acknowledged, and the table holds otherwise' if any(answer.startswith('200') for answer in answers) else 'failed, and something was written'
            if any(answer == '200 with a body' for answer in answers): return 'acknowledged with a body'
            return '' if answers == ['200'] * len(answers) else 'refused'

        def one_pair(numbered):
            slot, (name, value) = numbered
            if name in ENGINE_INSERT: return name, value, {}
            outcome = {kind: (judge(kind, answers, held), answers, held) for kind, (answers, held) in write(slot, [(name, value)]).items()}
            return name, value, {kind: got for kind, got in outcome.items() if got[0]}

        with concurrent.futures.ThreadPoolExecutor(WORKERS) as pool: results = list(pool.map(one_pair, enumerate(found, start=2)))
    finally:
        ch.drop_database(database)
    otherwise, refused = collections.defaultdict(list), set()
    for name, value, outcome in results:
        for kind, (verdict, answers, held) in outcome.items():
            if verdict == 'refused': refused.add(name)
            else: otherwise[name].append((value, kind, verdict, answers, held))
    print(f'of {len(results)} pairs {sum(1 for _, _, outcome in results if not outcome)} leave the three tables as without the setting')
    print(f'\n## acknowledged (200) with another state of the table or with a body, or failed with something written: {len(otherwise)} settings')
    for name, cases in sorted(otherwise.items()):
        value, kind, verdict, answers, held = cases[0]
        values = sorted({case[0] for case in cases})
        print(f'- {name} = {value}' + (f' (and {len(values) - 1} other values)' if len(values) > 1 else '') + f': the {kind}: {verdict}: answers {answers}, the table holds {json.dumps(held)}')
    print(f"\n## only the server's error, and nothing of the failed statement written: {len(refused - set(otherwise))} settings")
    return set(otherwise) == EXPECTED['writes'], f"{sorted(set(otherwise) ^ EXPECTED['writes'])}"


def scan_ddl(found):
    ch.TIMEOUT = 20
    database = ch.fresh_database()
    try:
        assert ch.run(database, ch.INCARNATION).acknowledged()

        def create(index, extra):
            made = {}
            tables = {'control': (f'control_{index}', ch.control(database).replace('EXISTS control(', f'EXISTS control_{index}(')),
                      'staged': (f'head_chunks_{index}', ch.STAGED.replace('EXISTS head_chunks(', f'EXISTS head_chunks_{index}(')),
                      'incarnation': (f'incarnation_{index}', ch.INCARNATION.replace('EXISTS incarnation(', f'EXISTS incarnation_{index}('))}
            for kind, (table, statement) in tables.items():
                answer = attempt(lambda: ch.run(database, statement, extra))
                if answer is None: made[kind] = 'lost'
                elif not answer.acknowledged(): made[kind] = 'error ' + answer.told()
                else:
                    shown = attempt(lambda: ch.run(database, f'SHOW CREATE TABLE {table} FORMAT TSVRaw'))
                    made[kind] = ('with a body: ' if answer.body else '') + ('not shown' if shown is None else re.sub(r'\s+', ' ', shown.text().replace(table, kind)).strip())
                attempt(lambda: ch.run(database, f'DROP TABLE IF EXISTS {table} SYNC'))
            return made

        expected = create(0, [])
        with concurrent.futures.ThreadPoolExecutor(4) as pool:
            results = list(pool.map(lambda numbered: (numbered[1][0], numbered[1][1], {kind: got for kind, got in create(numbered[0], [numbered[1]]).items() if got != expected[kind]}),
                                    enumerate(found, start=1)))
    finally:
        ch.TIMEOUT = 120
        ch.drop_database(database)
    acknowledged, refused = collections.defaultdict(list), set()
    for name, value, outcome in results:
        for kind, got in outcome.items():
            if got.startswith('error') or got == 'lost': refused.add(name)
            else:
                at = next((index for index, (ours, theirs) in enumerate(zip(expected[kind], got)) if ours != theirs), min(len(expected[kind]), len(got)))
                acknowledged[name].append((value, kind, got[max(0, at - 30):at + 90]))
    print(f'of {len(results)} pairs {sum(1 for _, _, outcome in results if not outcome)} create the three tables as without the setting')
    print(f'\n## acknowledged (200) and the table is another, or the answer has a body: {len(acknowledged)} settings')
    for name, cases in sorted(acknowledged.items()):
        value, kind, got = cases[0]
        print(f'- {name} = {value}: {kind}: …{got!r}')
    print(f"\n## only the server's error or no answer: {len(refused - set(acknowledged))} settings")
    return set(acknowledged) == EXPECTED['ddl'], f"{sorted(set(acknowledged) ^ EXPECTED['ddl'])}"


# A found setting, its other value as CREATE USER … SETTINGS takes it, and what the engine sends for it since.
PROFILES = [
    ('use_query_cache', "1, query_cache_nondeterministic_function_handling = 'ignore'"), ('run_query_in_background', '1'),
    ('http_response_headers', "'{\\'X-ClickHouse-Query-Id\\':\\'of-a-profile\\'}'"), ('format', "'TSV'"), ('input_format', "'TSVWithNames'"), ('output_format', "'Null'"),
    ('output_format_json_array_of_rows', '1'), ('framing_output_format', "'JSONEachPacketString'"), ('compression', "'gz'"),
    ('empty_result_for_aggregation_by_empty_set', '1'), ('aggregate_functions_null_for_empty', '1'), ('limit', '1'), ('offset', '1'), ('order', "'1 DESC'"), ('sort', "'-1'"),
    ('select', "'1 AS x'"), ('additional_result_filter', "'0'"), ('additional_table_filters', "'{\\'control\\':\\'0\\'}'"), ('implicit_table_at_top_level', "'control'"),
    ('data_type_default_nullable', '1'), ('deduplicate_insert', "'disable'"),
    ('min_insert_block_size_rows', '1, min_insert_block_size_bytes = 1, max_insert_block_size = 7, max_insert_block_size_bytes = 500, use_strict_insert_block_limits = 1'),
    ('filter', "'0'"),
]


def sent():
    # The reads go to a state that stays as it is; the writes to a database of their own.
    database, written = ch.fresh_database(), ch.fresh_database()
    users, ok = [], True
    try:
        stamp = ch.prepare(database, stale=3600)
        ch.prepare(written, stale=3600)
        statements = ch.reads(stamp)
        baseline = {label: ch.normal(ch.run(database, **arguments).text()) for label, arguments in statements}
        since = ch.SENT_SINCE
        slot = [3]

        def same_reads(user, extra):
            same = 0
            for label, arguments in statements:
                asked = 'asked-' + uuid.uuid4().hex
                answer = ch.run(database, user=user, **dict(arguments, settings=list(arguments.get('settings', ())) + extra + [('query_id', asked)]))
                same += answer.acknowledged() and ch.normal(answer.text()) == baseline[label] and answer.header('X-ClickHouse-Query-Id') == asked
            return same

        def writes(user, every, deduplicated, one_block):
            """The slot read while it is empty; a unit; the slot read back; another unit's block under its token; a staged INSERT
            twice; a registration; a CREATE TABLE. Then what the tables hold a moment later."""
            slot[0] += 1
            stage, session = f'stage-{slot[0]}', f'session-{slot[0]}'
            def read_slot(): return ch.run(written, ch.SLOT, ch.POINT + every, parameters=[('key', ch.slot_key(slot[0]))], user=user).text().strip()
            empty = read_slot()
            answers = [ch.run(written, ch.COMMIT, ch.commit_settings(slot[0]) + every + deduplicated + one_block, rows=unit(slot[0], stamp, 'first'), user=user)]
            at_once = json.loads(ch.run(written, DIGEST, parameters=[('seq', str(slot[0]))]).text())['rows']
            time.sleep(0.3)
            read_back = read_slot()
            answers.append(ch.run(written, ch.COMMIT, ch.commit_settings(slot[0]) + every + deduplicated + one_block, rows=unit(slot[0], stamp, 'second'), user=user))
            answers += [ch.run(written, ch.STAGE, ch.stage_settings(stage) + every + deduplicated, rows=ch.staged_rows(stage, 5), user=user) for _ in range(2)]
            answers.append(ch.run(written, ch.REGISTER, every, rows=ch.lines({'session': session, 'ok': 1}), user=user))
            answers.append(ch.run(written, ch.INCARNATION.replace('EXISTS incarnation(', f'EXISTS made_{slot[0]}('), every, user=user))
            time.sleep(0.5)
            made = json.loads(ch.run(written, "SELECT groupArray(concat(name, ' ', type)) AS columns FROM system.columns WHERE database = currentDatabase() AND table = {table:String} FORMAT JSONEachRow",
                                     parameters=[('table', f'made_{slot[0]}')]).text())['columns']
            held = json.loads(ch.run(written, DIGEST, parameters=[('seq', str(slot[0]))]).text())
            staged = json.loads(ch.run(written, STAGED_DIGEST, parameters=[('stage', stage)]).text())['rows']
            known = json.loads(ch.run(written, KNOWN, parameters=[('session', session)]).text())['ok']
            whole = ([answer.told() for answer in answers] == ['200'] * 6 and (empty, read_back) == ('{"holders":[]}', '{"holders":["first"]}')
                     and (at_once, held['rows'], held['blocks'], held['commits'], staged, known, made) == (40, 40, 1, ['first'], 5, 1, ['session String', 'ok UInt8']))
            return whole, (f"answers {' '.join(answer.told() for answer in answers)}; the slot read before the block {ascii(empty[:40])} and after it {ascii(read_back[:40])}; the slot at once {at_once} rows, "
                           f"later {held['rows']} rows in {held['blocks']} blocks of {held['commits']}; staged rows {staged}; registered {known}; table made with {made}")

        print(f'{len(statements)} reads; "the same": the answer of a server without the profile, naming the query id the client sent')
        print(f'without a profile, with the settings: the same on {same_reads(None, since)} of {len(statements)}; ' + writes(None, since, ch.DEDUPLICATED_SINCE, ch.ONE_BLOCK_SINCE)[1])
        for setting, value in PROFILES:
            user = 'exp_' + uuid.uuid4().hex[:12]
            created = ch.run('default', f'CREATE USER {user} IDENTIFIED WITH no_password SETTINGS {setting} = {value}')
            assert created.acknowledged(), created.text()
            users.append(user)
            for grant in (f'ALL ON {database}.*', f'ALL ON {written}.*', 'TABLE ENGINE ON *'): assert ch.run('default', f'GRANT {grant} TO {user}').acknowledged(), grant
            before, after = same_reads(user, []), same_reads(user, since)
            wrote_before, wrote_after = writes(user, [], [], []), writes(user, since, ch.DEDUPLICATED_SINCE, ch.ONE_BLOCK_SINCE)
            print(f'\n## a user whose profile has {setting} = {value}')
            print(f'   as sent at 9829b1f7: the same on {before} of {len(statements)} reads; writes {"as without the profile" if wrote_before[0] else "OTHERWISE"}: {wrote_before[1]}')
            print(f'   with the settings:   the same on {after} of {len(statements)} reads; writes {"as without the profile" if wrote_after[0] else "OTHERWISE"}: {wrote_after[1]}')
            if setting == 'filter':
                # No parameter of a request replaces it; a SETTINGS clause in the statement does.
                and_one = same_reads(user, since + [('filter', '1')])
                in_statement = 0
                for label, arguments in statements:
                    answer = ch.run(database, user=user, **dict(arguments, text=arguments['text'].replace(' FORMAT JSONEachRow', " SETTINGS filter = '' FORMAT JSONEachRow")))
                    in_statement += answer.acknowledged() and ch.normal(answer.text()) == baseline[label]
                empty = ch.run(database, ch.STAMP, ch.POINT + [('filter', '')])
                print(f"   with the settings and filter=1: the same on {and_one}; with SETTINGS filter = '' in the statement: the same on {in_statement}; filter= (empty) to a server without the profile: {empty.told()}")
                ok = ok and before < len(statements) and after < len(statements) and and_one < len(statements) and in_statement == len(statements) and not empty.acknowledged()
            else:
                ok = ok and (before < len(statements) or not wrote_before[0]) and after == len(statements) and wrote_after[0]
    finally:
        for user in users: ch.run('default', f'DROP USER IF EXISTS {user}')
        ch.drop_database(database)
        ch.drop_database(written)
    return ok, 'see above'


started = time.time()
print(f"ClickHouse {json.loads(ch.run('default', 'SELECT version() AS version FORMAT JSONEachRow').text())['version']}, phase {PHASE}")
ok, differing = sent() if PHASE == 'sent' else {'reads': scan_reads, 'writes': scan_writes, 'ddl': scan_ddl}[PHASE](pairs())
print(f'\nRESULT ({PHASE}, {time.time() - started:.0f} s): ' + ('as expected' if ok else f'NOT as expected: {differing}'))
sys.exit(0 if ok else 1)

#!/usr/bin/env python3
"""An explicitly synthetic consumer of one key of the managed ClickHouse provider, for the unit-graph VM checks: no
application, no protocol of a service. It signs in as the key's restricted user with the password file its unit was
given, writes a row into a table of its own database and reads it back; again at every SIGUSR1. What it prints are the
events nix/tests/service-unit-graph-snapshot.py counts; never a password, a statement or an answer's text.
Usage: clickhouse-unit-graph-consumer.py URL DATABASE USER PASSWORD_FILE TAG"""
import json
import os
import signal
import sys
import threading
import urllib.error
import urllib.parse
import urllib.request

url, database, user, password_file, tag = sys.argv[1:]
invocation = os.environ.get('INVOCATION_ID', '')
opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
asked = threading.Event()
stopped = threading.Event()


def event(name, **fields):
    print(json.dumps({'event': name, 'invocation': invocation, 'tag': tag, **fields}), flush=True)


def statement(text):
    """The server's exception code for a refused statement, None for one that ran; the password is read each time."""
    password = open(password_file).read().strip()
    request = urllib.request.Request(url + '/?' + urllib.parse.urlencode({'database': database}), data=text.encode(), method='POST',
        headers={'X-ClickHouse-User': user, 'X-ClickHouse-Key': password})
    try:
        with opener.open(request, timeout=30) as answer:
            return None, answer.read().decode().strip()
    except urllib.error.HTTPError as refusal:
        return refusal.headers.get('X-ClickHouse-Exception-Code') or str(refusal.code), ''
    except (urllib.error.URLError, OSError):
        return 'unreachable', ''


def probe():
    for text in ('CREATE TABLE IF NOT EXISTS graph_probe(n UInt64) ENGINE = MergeTree ORDER BY n', 'INSERT INTO graph_probe VALUES (1)',
            'SELECT currentUser() = {wanted:String} AND count() > 0 FROM graph_probe'.replace('{wanted:String}', "'" + user + "'")):
        code, body = statement(text)
        if code is not None:
            return code
    return None if body == '1' else 'unexpected-answer'


signal.signal(signal.SIGUSR1, lambda *_: asked.set())
signal.signal(signal.SIGTERM, lambda *_: (stopped.set(), asked.set()))
failure = probe()
if failure is not None:
    event('unit_graph_adapter_start_failed', code=failure)
    sys.exit(1)
# The handler is installed before this line: a signal sent after it is answered.
event('unit_graph_adapter_start')
while True:
    asked.wait()
    asked.clear()
    if stopped.is_set():
        break
    failure = probe()
    event('unit_graph_adapter_sql_probe_ok' if failure is None else 'unit_graph_adapter_sql_probe_failed', **({} if failure is None else {'code': failure}))

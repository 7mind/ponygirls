#!/usr/bin/env python3
"""A client of Haystack's HTTP API for haystack-clickhouse-vm, run in the guest: the health route, and an item written
and read with a configured token. It prints one JSON line: the HTTP status and what the test compares; never the token,
which it reads from the file it is given.
Usage: haystack-clickhouse-vm-client.py health | put TOKEN_FILE KEY TITLE | get TOKEN_FILE KEY | put-without-token KEY"""
import json
import os
import pathlib
import sys
import time
import urllib.error
import urllib.request

BASE = 'http://127.0.0.1:47328'
# Longer than the storage engine's bound of one statement (25 s), after which a request is answered 503.
TIMEOUT = 90
opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def request_id():
    """A UUID of version 7, as the service's clients make them."""
    raw = bytearray(os.urandom(16))
    raw[0:6] = int(time.time() * 1000).to_bytes(6, 'big')
    raw[6] = (raw[6] & 0x0F) | 0x70
    raw[8] = (raw[8] & 0x3F) | 0x80
    text = raw.hex()
    return '-'.join((text[0:8], text[8:12], text[12:16], text[16:20], text[20:32]))


def call(path, body=None, token_file=None):
    headers = {}
    if body is not None:
        headers['Content-Type'] = 'application/json'
    if token_file is not None:
        headers['Authorization'] = 'Bearer ' + pathlib.Path(token_file).read_text().strip()
    request = urllib.request.Request(BASE + path, data=None if body is None else json.dumps(body).encode(), headers=headers,
        method='GET' if body is None else 'POST')
    try:
        with opener.open(request, timeout=TIMEOUT) as answer:
            return answer.status, json.loads(answer.read())
    except urllib.error.HTTPError as refusal:
        try:
            return refusal.code, json.loads(refusal.read())
        except ValueError:
            return refusal.code, {}
    except (urllib.error.URLError, OSError):
        # No answer: the listener is not there, or the answer did not come in time.
        return 0, {}


def document(title):
    return json.dumps({'title': title, 'description': 'written by haystack-clickhouse-vm', 'fields': {}, 'type': 'fact', 'status': 'actual',
        'importance': 'low', 'human-attention': 'cleared', 'links': [], 'tags': []})


command, arguments = sys.argv[1], sys.argv[2:]
if command == 'health':
    status, answer = call('/api/v1/health')
    result = {'status': status, 'ok': answer.get('ok')}
elif command == 'put':
    token_file, key, title = arguments
    status, answer = call('/api/v1/put', {'key': key, 'document': {'json': document(title)}, 'expectedRevision': 0, 'requestId': request_id()}, token_file)
    result = {'status': status, 'revision': answer.get('revision'), 'replayed': answer.get('replayed'), 'code': answer.get('code')}
elif command == 'get':
    token_file, key = arguments
    status, answer = call('/api/v1/get', {'key': key, 'revision': None}, token_file)
    title = json.loads(answer['document']['json'])['title'] if status == 200 else None
    result = {'status': status, 'revision': answer.get('revision'), 'title': title, 'code': answer.get('code')}
elif command == 'put-without-token':
    (key,) = arguments
    status, answer = call('/api/v1/put', {'key': key, 'document': {'json': document('never written')}, 'expectedRevision': 0, 'requestId': request_id()})
    result = {'status': status, 'code': answer.get('code')}
else:
    sys.exit('unknown command')
print(json.dumps(result, sort_keys=True))

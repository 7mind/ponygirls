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

from ueba_vm_client import GuestApi

# Longer than the storage engine's bound of one statement (25 s), after which a request is answered 503.
TIMEOUT = 90


def request_id():
    """A UUID of version 7, as the service's clients make them."""
    raw = bytearray(os.urandom(16))
    raw[0:6] = int(time.time() * 1000).to_bytes(6, 'big')
    raw[6] = (raw[6] & 0x0F) | 0x70
    raw[8] = (raw[8] & 0x3F) | 0x80
    text = raw.hex()
    return '-'.join((text[0:8], text[8:12], text[12:16], text[16:20], text[20:32]))


def bearer(token_file):
    return {'Authorization': 'Bearer ' + pathlib.Path(token_file).read_text().strip()}


def document(title):
    return json.dumps({'title': title, 'description': 'written by haystack-clickhouse-vm', 'fields': {}, 'type': 'fact', 'status': 'actual',
        'importance': 'low', 'human-attention': 'cleared', 'links': [], 'tags': []})


def run(api, command, arguments):
    if command == 'health':
        status, answer, _ = api.call('/api/v1/health', 'Ack')
        return {'status': status, 'ok': answer.get('ok')}
    if command in ('put', 'put-without-token'):
        if command == 'put':
            token_file, key, title = arguments
            headers = bearer(token_file)
        else:
            (key,) = arguments
            title, headers = 'never written', {}
        body = {'key': key, 'document': {'json': document(title)}, 'expectedRevision': 0, 'requestId': request_id()}
        status, answer, _ = api.call('/api/v1/put', 'PutResult', 'PutRequest', body, headers)
        if command == 'put-without-token':
            return {'status': status, 'code': answer.get('code')}
        return {'status': status, 'revision': answer.get('revision'), 'replayed': answer.get('replayed'), 'code': answer.get('code')}
    if command == 'get':
        token_file, key = arguments
        status, answer, _ = api.call('/api/v1/get', 'Item', 'GetRequest', {'key': key, 'revision': None}, bearer(token_file))
        title = json.loads(answer['document']['json'])['title'] if status == 200 else None
        return {'status': status, 'revision': answer.get('revision'), 'title': title, 'code': answer.get('code')}
    sys.exit('unknown command')


with GuestApi('haystack', 47328, timeout=TIMEOUT) as api:
    print(json.dumps(run(api, sys.argv[1], sys.argv[2:]), sort_keys=True))

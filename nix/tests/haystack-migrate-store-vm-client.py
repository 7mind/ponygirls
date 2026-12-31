#!/usr/bin/env python3
"""A client of Haystack's HTTP API for haystack-migrate-store-vm, run in the guest: items with a configured or an issued
token, a browser's sign-in, its session and a token it issues. It prints one JSON line: the HTTP status and what the
test compares. It never prints a token, a password or a cookie: it reads each from the file it is given and writes the
ones the service gives (the session's cookie, the issued token) into files of mode 0600.
Usage: haystack-migrate-store-vm-client.py
  health
  put TOKEN_FILE KEY TITLE EXPECTED_REVISION REQUEST_ID | get TOKEN_FILE KEY [REVISION] | history TOKEN_FILE KEY
  whoami TOKEN_FILE
  login LOGIN PASSWORD_FILE COOKIE_FILE | account COOKIE_FILE | issue COOKIE_FILE NAME SECRET_FILE"""
import json
import os
import pathlib
import sys

from ueba_vm_client import GuestApi

# The browser's origin (the module's publicUrl): the account routes take a request of that authority only.
ORIGIN = 'https://memory.cutover.test'
HOST = 'memory.cutover.test'
# Longer than the storage engine's bound of one statement (25 s), after which a request is answered 503.
TIMEOUT = 90


def secret(path):
    return pathlib.Path(path).read_text().strip()


def keep(path, value):
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(descriptor, 'w') as file:
        file.write(value + '\n')


def bearer(token_file):
    return {'Authorization': 'Bearer ' + secret(token_file)}


def browser(cookie_file=None):
    headers = {'Host': HOST, 'Origin': ORIGIN}
    if cookie_file is not None:
        headers['Cookie'] = secret(cookie_file)
    return headers


def document(title):
    return json.dumps({'title': title, 'description': 'written by haystack-migrate-store-vm', 'fields': {}, 'type': 'fact', 'status': 'actual',
        'importance': 'low', 'human-attention': 'cleared', 'links': [], 'tags': ['cutover']})


def item(status, answer):
    title = json.loads(answer['document']['json'])['title'] if status == 200 else None
    metadata = answer.get('metadata') or {}
    return {'status': status, 'revision': answer.get('revision'), 'title': title, 'createdBy': metadata.get('createdBy'), 'modifiedBy': metadata.get('modifiedBy'),
        'modifiedAt': metadata.get('modifiedAt'), 'code': answer.get('code')}


def run(api, command, arguments):
    if command == 'health':
        status, answer, _ = api.call('/api/v1/health', 'Ack')
        return {'status': status, 'ok': answer.get('ok')}
    if command == 'put':
        token_file, key, title, expected, request_id = arguments
        body = {'key': key, 'document': {'json': document(title)}, 'expectedRevision': int(expected), 'requestId': request_id}
        status, answer, _ = api.call('/api/v1/put', 'PutResult', 'PutRequest', body, bearer(token_file))
        return {'status': status, 'revision': answer.get('revision'), 'replayed': answer.get('replayed'), 'code': answer.get('code')}
    if command == 'get':
        token_file, key = arguments[:2]
        body = {'key': key, 'revision': int(arguments[2]) if len(arguments) > 2 else None}
        status, answer, _ = api.call('/api/v1/get', 'Item', 'GetRequest', body, bearer(token_file))
        return item(status, answer)
    if command == 'history':
        token_file, key = arguments
        status, answer, _ = api.call('/api/v1/history', 'HistoryResult', 'HistoryRequest', {'key': key}, bearer(token_file))
        return {'status': status, 'revisions': answer.get('revisions'), 'code': answer.get('code')}
    if command == 'whoami':
        (token_file,) = arguments
        status, answer, _ = api.call('/api/v1/whoami', 'Identity', headers=bearer(token_file))
        return {'status': status, 'userId': answer.get('userId'), 'userType': answer.get('userType'), 'tokenId': answer.get('tokenId'), 'code': answer.get('code')}
    if command == 'login':
        login, password_file, cookie_file = arguments
        status, answer, headers = api.call('/api/account/v1/login', body={'login': login, 'password': secret(password_file)}, headers=browser())
        cookie = (headers.get('Set-Cookie') or '').split(';', 1)[0]
        if status == 200:
            assert '=' in cookie, 'the sign-in set no cookie'
            keep(cookie_file, cookie)
        return {'status': status, 'code': answer.get('code')}
    if command == 'account':
        (cookie_file,) = arguments
        status, answer, _ = api.call('/api/account/v1', headers=browser(cookie_file))
        user = answer.get('user') or {}
        return {'status': status, 'user': user.get('id'), 'login': user.get('login'), 'tokens': sorted(token.get('name') for token in answer.get('tokens') or []), 'code': answer.get('code')}
    if command == 'issue':
        cookie_file, name, secret_file = arguments
        status, answer, _ = api.call('/api/account/v1', headers=browser(cookie_file))
        assert status == 200, status
        headers = {**browser(cookie_file), 'X-Account-Actor': answer['user']['actor']}
        status, answer, _ = api.call('/api/account/v1/tokens', body={'name': name, 'scopes': ['api']}, headers=headers)
        if status == 200:
            keep(secret_file, answer['secret'])
        return {'status': status, 'name': (answer.get('token') or {}).get('name'), 'code': answer.get('code')}
    sys.exit('unknown command')


with GuestApi('haystack', 47328, timeout=TIMEOUT) as api:
    print(json.dumps(run(api, sys.argv[1], sys.argv[2:]), sort_keys=True))

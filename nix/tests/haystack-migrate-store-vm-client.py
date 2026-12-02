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
import urllib.error
import urllib.request

BASE = 'http://127.0.0.1:47328'
# The browser's origin (the module's publicUrl): the account routes take a request of that authority only.
ORIGIN = 'https://memory.cutover.test'
HOST = 'memory.cutover.test'
# Longer than the storage engine's bound of one statement (25 s), after which a request is answered 503; and than a
# password's derivation under emulation.
TIMEOUT = 180
opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def secret(path):
    return pathlib.Path(path).read_text().strip()


def keep(path, value):
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(descriptor, 'w') as file:
        file.write(value + '\n')


def call(path, body=None, headers=None, method=None):
    headers = dict(headers or {})
    if body is not None:
        headers['Content-Type'] = 'application/json'
    request = urllib.request.Request(BASE + path, data=None if body is None else json.dumps(body).encode(), headers=headers,
        method=method or ('GET' if body is None else 'POST'))
    try:
        with opener.open(request, timeout=TIMEOUT) as answer:
            return answer.status, json.loads(answer.read()), answer.headers
    except urllib.error.HTTPError as refusal:
        try:
            return refusal.code, json.loads(refusal.read()), refusal.headers
        except ValueError:
            return refusal.code, {}, refusal.headers
    except (urllib.error.URLError, OSError):
        # No answer: the listener is not there, or the answer did not come in time.
        return 0, {}, {}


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


command, arguments = sys.argv[1], sys.argv[2:]
if command == 'health':
    status, answer, _ = call('/api/v1/health')
    result = {'status': status, 'ok': answer.get('ok')}
elif command == 'put':
    token_file, key, title, expected, request_id = arguments
    status, answer, _ = call('/api/v1/put', {'key': key, 'document': {'json': document(title)}, 'expectedRevision': int(expected), 'requestId': request_id}, bearer(token_file))
    result = {'status': status, 'revision': answer.get('revision'), 'replayed': answer.get('replayed'), 'code': answer.get('code')}
elif command == 'get':
    token_file, key = arguments[:2]
    status, answer, _ = call('/api/v1/get', {'key': key, 'revision': int(arguments[2]) if len(arguments) > 2 else None}, bearer(token_file))
    result = item(status, answer)
elif command == 'history':
    token_file, key = arguments
    status, answer, _ = call('/api/v1/history', {'key': key}, bearer(token_file))
    result = {'status': status, 'revisions': answer.get('revisions'), 'code': answer.get('code')}
elif command == 'whoami':
    (token_file,) = arguments
    status, answer, _ = call('/api/v1/whoami', headers=bearer(token_file))
    result = {'status': status, 'userId': answer.get('userId'), 'userType': answer.get('userType'), 'tokenId': answer.get('tokenId'), 'code': answer.get('code')}
elif command == 'login':
    login, password_file, cookie_file = arguments
    status, answer, headers = call('/api/account/v1/login', {'login': login, 'password': secret(password_file)}, browser())
    cookie = (headers.get('Set-Cookie') or '').split(';', 1)[0]
    if status == 200:
        assert '=' in cookie, 'the sign-in set no cookie'
        keep(cookie_file, cookie)
    result = {'status': status, 'code': answer.get('code')}
elif command == 'account':
    (cookie_file,) = arguments
    status, answer, _ = call('/api/account/v1', headers=browser(cookie_file))
    user = answer.get('user') or {}
    result = {'status': status, 'user': user.get('id'), 'login': user.get('login'), 'tokens': sorted(token.get('name') for token in answer.get('tokens') or []), 'code': answer.get('code')}
elif command == 'issue':
    cookie_file, name, secret_file = arguments
    status, answer, _ = call('/api/account/v1', headers=browser(cookie_file))
    assert status == 200, status
    status, answer, _ = call('/api/account/v1/tokens', {'name': name, 'scopes': ['api']}, {**browser(cookie_file), 'X-Account-Actor': answer['user']['actor']})
    if status == 200:
        keep(secret_file, answer['secret'])
    result = {'status': status, 'name': (answer.get('token') or {}).get('name'), 'code': answer.get('code')}
else:
    sys.exit('unknown command')
print(json.dumps(result, sort_keys=True))

#!/usr/bin/env python3
"""Blabber's proxy listener as the Home Manager stack renders it, run by an owned nginx in front of a recording stub
backend on the backend's port: the page's headers pass as the backend sent them, a foreign Host is the listener's
421, the live socket's upgrade and frames pass, a long poll's answer is not buffered, `/` is the backend's page (404
when headless), an absent backend is the fixed 503, and nothing of a request reaches nginx's log.
Behavioral-Active / Blackbox-GoodCommunication (local nginx and a local stub only).
"""
import base64
import hashlib
import json
import os
import re
import secrets
import socket
import subprocess
import sys
import tempfile
import threading
from pathlib import Path
from ueba_fixture import MEDIA_TYPE, UebaFixture

cases = json.loads(Path(sys.argv[1]).read_text())
output = Path(sys.argv[2])
passed = []
with_wire = UebaFixture()
ack = with_wire.encode('blabber', 'Ack', {'ok': True})
pull = with_wire.encode('blabber', 'PullRequest', dict(room='deploy-sync', sessionKey='sample', after=0, limit=1, waitMs=0, activity='Idle'))
answer = with_wire.encode('blabber', 'PullResult', dict(messages=[], omitted=0, next=0))
post = with_wire.encode('blabber', 'PostRequest', dict(room='deploy-sync', sessionKey='sample', to=[], body='message', replyTo=None, requestId='unique'))
missing = with_wire.encode('blabber', 'Failure', dict(code='not-found', message='no such file', reason=None))
invalid = with_wire.encode('blabber', 'Failure', dict(code='invalid', message='invalid websocket handshake', reason=None))
hello = with_wire.encode('blabber', 'LiveFrame', dict(kind='hello', nonce=None, clientTs=None, serverTs=1, room=None, head=None))
ping = with_wire.encode('blabber', 'LiveFrame', dict(kind='ping', nonce=secrets.token_hex(16), clientTs=1, serverTs=None, room=None, head=None))
with_wire.close()
# How long one step may take before the check fails; a deadline, never a wait.
DEADLINE = 10
PING_INTERVAL = 30  # LiveTiming.Production: the server pings an open live socket every 30 s
CSP = ("default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'; font-src 'self'; "
       "object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'")
PAGE_HEADERS = [('Content-Security-Policy', CSP), ('X-Content-Type-Options', 'nosniff'), ('X-Frame-Options', 'DENY'),
                ('Referrer-Policy', 'no-referrer')]
# What nginx itself adds to every answer it passes (it hides the backend's Date and Server).
PROXY_OWN = {'server', 'date', 'connection'}
WEBSOCKET_GUID = '258EAFA5-E914-47DA-95CA-C5AB0DC11B85'


def free_port():
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        return sock.getsockname()[1]


def read_head(sock):
    """The bytes of a message head up to and including the blank line, and whatever followed it."""
    data = b''
    while b'\r\n\r\n' not in data:
        chunk = sock.recv(65536)
        if not chunk:
            raise AssertionError('connection closed before the end of a message head: %r' % data[:200])
        data += chunk
    head, rest = data.split(b'\r\n\r\n', 1)
    lines = head.decode('latin-1').split('\r\n')
    headers = [tuple(part.strip() for part in line.split(':', 1)) for line in lines[1:]]
    return lines[0], headers, rest


def read_exactly(sock, count, already=b''):
    data = already
    while len(data) < count:
        chunk = sock.recv(count - len(data))
        if not chunk:
            raise AssertionError('connection closed after %d of %d bytes' % (len(data), count))
        data += chunk
    return data


def values(headers, name):
    return [value for key, value in headers if key.lower() == name.lower()]


def frame(payload, masked):
    """One final binary frame of fewer than 126 bytes."""
    assert len(payload) < 126
    if not masked:
        return bytes([0x82, len(payload)]) + payload
    mask = secrets.token_bytes(4)
    return bytes([0x82, 0x80 | len(payload)]) + mask + bytes(b ^ mask[i % 4] for i, b in enumerate(payload))


def read_frame(sock, already=b''):
    head = read_exactly(sock, 2, already)
    rest = head[2:]
    first, second = head[0], head[1]
    assert first == 0x82, 'not a final binary frame: %x' % first
    length = second & 0x7f
    assert length < 126
    if second & 0x80:
        body = read_exactly(sock, 4 + length, rest)
        mask, payload = body[:4], body[4:4 + length]
        return bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
    return read_exactly(sock, length, rest)[:length]


class Backend:
    """The stub on the backend's port: records every request head it receives and answers by path. A long poll waits
    for `release`, a live socket for `hang_up`: the test decides, no timer."""

    def __init__(self, port):
        self.received = []
        self.sent = {}
        self.release = threading.Event()
        self.hang_up = threading.Event()
        self.lock = threading.Lock()
        self.listener = socket.socket()
        self.listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.port = port
        self.listener.bind(('127.0.0.1', port))
        self.listener.listen(64)
        self.thread = threading.Thread(target=self.accept, daemon=True)
        self.thread.start()

    def accept(self):
        while True:
            try:
                connection, _ = self.listener.accept()
            except OSError:
                return
            threading.Thread(target=self.handle, args=(connection,), daemon=True).start()

    def stop(self):
        """Closes the port: a thread blocked in accept keeps a merely closed listener open, a shut down one returns."""
        if self.listener.fileno() == -1:
            return
        self.listener.shutdown(socket.SHUT_RDWR)
        self.listener.close()
        self.thread.join(DEADLINE)
        assert not self.thread.is_alive(), 'the stub still accepts'
        try:
            socket.create_connection(('127.0.0.1', self.port), timeout=DEADLINE).close()
            raise AssertionError('the stub port still accepts')
        except ConnectionRefusedError:
            pass

    def answer(self, connection, key, status, headers, body):
        with self.lock:
            self.sent[key] = headers
        head = 'HTTP/1.1 %s\r\n' % status + ''.join('%s: %s\r\n' % pair for pair in headers) + '\r\n'
        connection.sendall(head.encode('latin-1') + body)

    def handle(self, connection):
        with connection:
            connection.settimeout(DEADLINE * 3)
            line, headers, rest = read_head(connection)
            method, target, _ = line.split(' ')
            with self.lock:
                self.received.append((method, target, headers))
            length = int((values(headers, 'Content-Length') or ['0'])[0])
            payload = read_exactly(connection, length, rest)
            path = target.split('?')[0]
            if path in ('/', '/index.html'):
                body = b'<!doctype html><title>Blabber</title>'
                self.answer(connection, path, '200 OK', [('Content-Length', str(len(body))), ('Content-Type', 'text/html')]
                            + PAGE_HEADERS + [('Cache-Control', 'no-store')], body)
            elif path == '/assets/index-CU165U6v.js':
                body = b'export const bundle = 1;'
                tag = '"%s"' % hashlib.sha256(body).hexdigest()
                self.answer(connection, path, '200 OK', [('Content-Length', str(len(body))), ('Content-Type', 'application/javascript'),
                            ('ETag', tag)] + PAGE_HEADERS + [('Cache-Control', 'public, max-age=31536000, immutable')], body)
            elif path == '/api/v1/live':
                # As the server's handshake: HTTP/1.1, an upgrade to websocket, one key, exactly one version 13.
                keys = values(headers, 'Sec-WebSocket-Key')
                if (line.split(' ')[2] != 'HTTP/1.1' or values(headers, 'Sec-WebSocket-Version') != ['13'] or len(keys) != 1
                        or [v.lower() for v in values(headers, 'Upgrade')] != ['websocket']
                        or 'upgrade' not in [part.strip().lower() for v in values(headers, 'Connection') for part in v.split(',')]):
                    body = invalid
                    self.answer(connection, path, '400 Bad Request', [('Content-Length', str(len(body))), ('Content-Type', MEDIA_TYPE),
                                ('Cache-Control', 'no-store')], body)
                    return
                key = keys[0]
                accept = base64.b64encode(hashlib.sha1((key + WEBSOCKET_GUID).encode()).digest()).decode()
                self.answer(connection, path, '101 Switching Protocols',
                            [('Upgrade', 'websocket'), ('Connection', 'Upgrade'), ('Sec-WebSocket-Accept', accept)], b'')
                connection.sendall(frame(hello, masked=False))
                connection.sendall(frame(read_frame(connection), masked=False))
                self.hang_up.wait(DEADLINE * 3)
            elif path == '/api/v1/pull':
                assert payload == pull and values(headers, 'Content-Type') == [MEDIA_TYPE]
                assert values(headers, 'Accept') == [MEDIA_TYPE]
                body = answer
                self.answer(connection, path, '200 OK', [('Content-Length', str(len(body))), ('Content-Type', MEDIA_TYPE),
                            ('Cache-Control', 'no-store')], body[:10])
                self.release.wait(DEADLINE * 3)
                connection.sendall(body[10:])
            elif path == '/api/v1/health':
                body = ack
                self.answer(connection, path, '200 OK', [('Content-Length', str(len(body))), ('Content-Type', MEDIA_TYPE),
                            ('Cache-Control', 'no-store')], body)
            else:
                # As the server answers a missing file (WebRootSuite asserts the same list): the Failure's headers, then the page's.
                body = missing
                self.answer(connection, path, '404 Not Found', [('Content-Length', str(len(body))), ('Content-Type', MEDIA_TYPE),
                            ('Cache-Control', 'no-store')] + PAGE_HEADERS, body)


def request(port, method, target, headers, body=b''):
    """One request on its own connection: status, the header list as received (duplicates kept), the body."""
    with socket.create_connection(('127.0.0.1', port), timeout=DEADLINE) as sock:
        head = '%s %s HTTP/1.1\r\n' % (method, target) + ''.join('%s: %s\r\n' % pair for pair in headers)
        head += 'Content-Length: %d\r\nConnection: close\r\n\r\n' % len(body) if body or method == 'POST' else 'Connection: close\r\n\r\n'
        sock.sendall(head.encode('latin-1') + body)
        line, received, rest = read_head(sock)
        length = values(received, 'Content-Length')
        data = read_exactly(sock, int(length[0]), rest) if length else rest + b''.join(iter(lambda: sock.recv(65536), b''))
        return int(line.split(' ')[1]), received, data


def parse(text):
    """nginx's configuration as a tree of (name, arguments, block or None); comments are not directives."""
    tokens, index = [], 0
    while index < len(text):
        char = text[index]
        if char.isspace():
            index += 1
        elif char == '#':
            end = text.find('\n', index)
            index = len(text) if end < 0 else end
        elif char in '{};':
            tokens.append(char)
            index += 1
        elif char in '"\'':
            end = index + 1
            while text[end] != char:
                end += 2 if text[end] == '\\' else 1
            tokens.append(text[index + 1:end])
            index = end + 1
        else:
            end = index
            while end < len(text) and not text[end].isspace() and text[end] not in '{};"\'':
                end += 1
            tokens.append(text[index:end])
            index = end

    def block(position):
        items, words = [], []
        while position < len(tokens):
            token = tokens[position]
            if token == ';':
                items.append((words[0], words[1:], None))
                words, position = [], position + 1
            elif token == '{':
                inner, position = block(position + 1)
                items.append((words[0], words[1:], inner))
                words = []
            elif token == '}':
                assert not words, words
                return items, position + 1
            else:
                words.append(token)
                position += 1
        assert not words, words
        return items, position
    tree, _ = block(0)
    return tree


def named(items, name):
    return [item for item in items if item[0] == name]


def run(case):
    name = case['name']
    with tempfile.TemporaryDirectory(prefix='blabber-proxy-test-') as temporary:
        root = Path(temporary)
        state = root / 'state'
        (state / 'nginx' / 'body').mkdir(parents=True)
        (state / 'nginx' / 'proxy').mkdir()
        config = Path(case['proxyConfig']).read_text()
        assert config.count(case['stateDirectory']) > 0
        config = config.replace(case['stateDirectory'], str(state))
        assert config.count(case['address'] + ':') > 0
        config = config.replace(case['address'] + ':', '127.0.0.1:')
        listeners = sorted({int(port) for port in re.findall(r'listen [0-9.]+:(\d+)', config)})
        assert case['listenerPort'] in listeners, listeners
        ports = {old: free_port() for old in listeners + [case['backendPort']]}
        for old, new in ports.items():
            config, count = re.subn(r':%d(?!\d)' % old, ':%d' % new, config)
            assert count > 0, old
        public, backend_port = ports[case['listenerPort']], ports[case['backendPort']]
        (root / 'nginx.conf').write_text(config)
        # The mode the case declares, against what the module rendered: a wrong default cannot turn a page case headless.
        assert (case['renderedWebRoot'] is not None) == case['expectPage'], (case['expectPage'], case['renderedWebRoot'])

        # The active timeouts of the live socket and the long poll (comments are no directives): the backend's own setting in
        # the location that proxies them, and none in the server or http block that a location would inherit.
        [http] = named(parse(config), 'http')
        [server] = [item for item in named(http[2], 'server') if ['127.0.0.1:%d' % public] in [d[1] for d in named(item[2], 'listen')]]
        [api] = [item for item in named(server[2], 'location') if item[1] == ['/api/']]
        assert [d[1] for d in named(api[2], 'proxy_read_timeout')] == [['%ds' % case['readTimeoutSeconds']]], api
        assert case['readTimeoutSeconds'] > max(case['pullMaxWaitMs'] // 1000, case['pullMaxWaitMsBound'] // 1000, PING_INTERVAL)
        for directive in ('proxy_read_timeout', 'proxy_send_timeout', 'send_timeout', 'proxy_buffering'):
            assert named(server[2], directive) == [] and named(http[2], directive) == [], directive
        assert [d[1] for d in named(api[2], 'proxy_buffering')] == [['off']], api
        pages = [item for item in named(server[2], 'location') if item[1] == ['/']]
        assert len(pages) == 1 and (named(pages[0][2], 'proxy_pass') != []) == case['expectPage'], pages
        passed.append(name + '-declared-mode-is-rendered')
        passed.append(name + '-active-read-timeout-above-pull-and-ping')

        log_path = root / 'nginx.log'
        log = log_path.open('wb')
        backend = Backend(backend_port)
        process = subprocess.Popen([os.environ['NGINX_EXECUTABLE'], '-e', 'stderr', '-p', str(root) + '/', '-c', str(root / 'nginx.conf'), '-g', 'daemon off;'],
                                   stdout=log, stderr=log)
        try:
            ready = threading.Event()
            for _ in range(DEADLINE * 20):
                if process.poll() is not None:
                    raise AssertionError('owned nginx exited before bind: ' + log_path.read_text())
                try:
                    with socket.create_connection(('127.0.0.1', public), timeout=.2):
                        break
                except OSError:
                    ready.wait(.05)
            else:
                raise AssertionError('owned nginx readiness deadline')
            own = '%s:%d' % (case['hostname'], public)

            def admitted(host, path='/api/v1/health'):
                before = len(backend.received)
                status, reply, body = request(public, 'GET', path, [('Host', host), ('Accept', MEDIA_TYPE)])
                assert (status, body) == (200, ack), (host, status, body)
                assert values(reply, 'Content-Type') == [MEDIA_TYPE]
                assert values(backend.received[before][2], 'Host') == [host], backend.received[before]

            # The listener's own authority, with and without its port, and the public one behind an edge: passed with the
            # browser's Host. Any other Host is the listener's 421 and never reaches the backend.
            for host in [own, case['hostname']] + case['publicHosts']:
                admitted(host)
            passed.append(name + '-own-authorities-reach-backend-with-browser-host')
            before = len(backend.received)
            for host in ['elsewhere.example', '%s:%d' % (case['hostname'], public + 1), 'sub.' + case['hostname'], case['hostname'] + '.example',
                         '127.0.0.1:%d' % public]:
                status, _, _ = request(public, 'GET', '/', [('Host', host)])
                assert status == 421, (host, status)
                status, _, _ = request(public, 'GET', '/api/v1/health', [('Host', host)])
                assert status == 421, (host, status)
            assert len(backend.received) == before, backend.received[before:]
            passed.append(name + '-foreign-host-421-not-forwarded')

            # The forwarded request: the browser's Host, the scheme and address, and a plain request's Connection: close.
            sent = backend.received[-1][2]
            assert values(sent, 'X-Forwarded-Proto') == ['http'] and values(sent, 'X-Forwarded-For') == ['127.0.0.1'], sent
            assert values(sent, 'Connection') == ['close'] and values(sent, 'Upgrade') == [], sent
            passed.append(name + '-forwarded-headers')

            if case['expectPage']:
                # The page: every header as the backend sent it, none dropped or doubled; nginx adds only its own.
                for path in ['/', '/index.html', '/assets/index-CU165U6v.js', '/missing.js']:
                    status, received, body = request(public, 'GET', path, [('Host', own)])
                    assert status == (404 if path == '/missing.js' else 200), (path, status)
                    sent = backend.sent['/' if path == '/' else path]
                    for key, _ in sent:
                        assert values(received, key) == values(sent, key), (path, key, values(received, key), values(sent, key))
                    extra = {key.lower() for key, _ in received} - {key.lower() for key, _ in sent}
                    assert extra == PROXY_OWN, (path, extra)
                    assert int(values(received, 'Content-Length')[0]) == len(body)
                    if path in ('/', '/index.html'):
                        assert body == b'<!doctype html><title>Blabber</title>'
                passed.append(name + '-page-headers-as-sent-none-dropped-none-doubled')
                passed.append(name + '-backend-not-found-passes')
            else:
                before = len(backend.received)
                for path in ['/', '/index.html', '/assets/index-CU165U6v.js']:
                    status, _, _ = request(public, 'GET', path, [('Host', own)])
                    assert status == 404, (path, status)
                assert len(backend.received) == before, backend.received[before:]
                passed.append(name + '-headless-page-404-at-listener')

            # The live socket: the upgrade reaches the backend with its headers, the 101 reaches the client, frames pass both
            # ways while the socket stays open.
            key = base64.b64encode(secrets.token_bytes(16)).decode()
            with socket.create_connection(('127.0.0.1', public), timeout=DEADLINE) as sock:
                sock.sendall(('GET /api/v1/live HTTP/1.1\r\nHost: %s\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: %s\r\n'
                              'Sec-WebSocket-Version: 13\r\nOrigin: http://%s\r\n\r\n' % (own, key, own)).encode())
                line, received, rest = read_head(sock)
                assert line.startswith('HTTP/1.1 101 '), line
                assert values(received, 'Upgrade') == ['websocket'] and [v.lower() for v in values(received, 'Connection')] == ['upgrade'], received
                assert values(received, 'Sec-WebSocket-Accept') == [base64.b64encode(hashlib.sha1((key + WEBSOCKET_GUID).encode()).digest()).decode()]
                upgrade = backend.received[-1]
                assert upgrade[:2] == ('GET', '/api/v1/live'), upgrade
                assert values(upgrade[2], 'Upgrade') == ['websocket'] and values(upgrade[2], 'Connection') == ['upgrade'], upgrade
                assert values(upgrade[2], 'Sec-WebSocket-Key') == [key] and values(upgrade[2], 'Origin') == ['http://' + own], upgrade
                assert read_frame(sock, rest) == hello
                sock.sendall(frame(ping, masked=True))
                assert read_frame(sock) == ping
                backend.hang_up.set()
            passed.append(name + '-live-upgrade-and-frames-pass')

            # The long poll: the backend's first bytes reach the client while the backend still holds the answer.
            with socket.create_connection(('127.0.0.1', public), timeout=DEADLINE) as sock:
                sock.sendall(('POST /api/v1/pull HTTP/1.1\r\nHost: %s\r\nAccept: %s\r\nContent-Type: %s\r\nContent-Length: %d\r\n\r\n'
                              % (own, MEDIA_TYPE, MEDIA_TYPE, len(pull))).encode() + pull)
                line, received, rest = read_head(sock)
                assert line.startswith('HTTP/1.1 200 '), line
                first = read_exactly(sock, 10, rest)
                assert not backend.release.is_set()
                assert first == answer[:10] and len(first) < len(answer), first
                backend.release.set()
                assert first + read_exactly(sock, len(answer) - len(first)) == answer
            passed.append(name + '-long-poll-unbuffered')

            # An absent backend: a bodyless 503 with Retry-After for the API and (with a web root) the page; nothing of
            # the request (query, credential) in nginx's log.
            backend.stop()
            canary = secrets.token_hex(24)
            routes = [('POST', '/api/v1/post?private=' + canary), ('GET', '/api/v1/live?private=' + canary)]
            if case['expectPage']:
                routes.append(('GET', '/index.html?private=' + canary))
            for method, target in routes:
                status, received, body = request(public, method, target, [('Host', own), ('Authorization', 'Bearer ' + canary),
                                                                          ('Accept', MEDIA_TYPE), ('Content-Type', MEDIA_TYPE)], post if method == 'POST' else b'')
                assert status == 503, (target, status)
                assert body == b'' and values(received, 'Content-Length') == ['0'], (target, received)
                assert values(received, 'Retry-After') == ['5'] and values(received, 'Cache-Control') == ['no-store'], received
                assert values(received, 'Content-Type') == ['application/octet-stream'], received
            passed.append(name + '-absent-backend-empty-503-retry-after')
        finally:
            process.terminate()
            try:
                process.wait(timeout=DEADLINE)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
            log.close()
            backend.release.set()
            backend.hang_up.set()
            backend.stop()
        text = log_path.read_text()
        assert canary not in text, 'a request reached the log'
        passed.append(name + '-request-canary-not-logged')


for case in cases:
    run(case)
output.write_text(json.dumps({'tests': passed, 'cases': len(passed), 'failures': 0, 'errors': 0, 'skips': 0}, indent=2) + '\n')

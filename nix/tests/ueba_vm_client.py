"""Bounded HTTP over the guest's own loopback. Never follow a redirect with credentials."""
import http.client

from ueba_fixture import MEDIA_TYPE, UebaFixture


MAX_REPLY = 8 * 1024 * 1024


class GuestApi:
    def __init__(self, service, port, timeout=None):
        self.service = service
        self.port = port
        self.timeout = timeout

    def __enter__(self):
        self.wire = UebaFixture()
        return self

    def __exit__(self, *exc):
        self.wire.close()

    def _send(self, method, path, headers, data):
        connection = http.client.HTTPConnection('127.0.0.1', self.port, timeout=self.timeout)
        try:
            connection.request(method, path, body=data, headers=headers)
            response = connection.getresponse()
            payload = response.read(MAX_REPLY + 1)
            assert len(payload) <= MAX_REPLY, 'oversized guest response'
            return response.status, payload, response.headers
        finally:
            connection.close()

    def call(self, path, reply_type=None, request_type=None, body=None, headers=None):
        method = 'GET' if body is None else 'POST'
        account = path.startswith('/api/account/')
        service = 'account' if account else self.service
        if account:
            request_type = f'{method} {path}'
        outgoing = {**(headers or {}), 'Accept': MEDIA_TYPE}
        data = None
        if body is not None:
            outgoing['Content-Type'] = MEDIA_TYPE
            data = self.wire.encode(service, request_type, body)
        try:
            status, payload, received = self._send(method, path, outgoing, data)
        except OSError:
            # Haystack observes the listener both up and down during a store cut-over.
            return 0, {}, {}
        assert received.get_all('Content-Type') == [MEDIA_TYPE], f'non-UEBA response (HTTP {status})'
        if account:
            reply_type = f'{method} {path} {status}'
        elif status >= 400:
            reply_type = 'Failure'
        return status, self.wire.decode(service, reply_type, payload), received

    def download(self, path, headers):
        status, payload, _ = self._send('GET', path, headers, None)
        assert status == 200, status
        return payload

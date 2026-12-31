"""For owned acceptance fixtures only: run the checked-in Baboon codecs, not a second schema."""
import atexit
import json
from contextlib import suppress
from pathlib import Path
import struct
import subprocess
import threading


MEDIA_TYPE = 'application/x-baboon-ueba'


class UebaFixture:
    def __init__(self):
        self._lock = threading.Lock()
        self._child = subprocess.Popen(
            ['node', '--disable-warning=ExperimentalWarning', str(Path(__file__).with_suffix('.mjs'))],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE,
        )
        atexit.register(self.close)

    def close(self):
        with self._lock:
            with suppress(BrokenPipeError):
                self._child.stdin.close()
            self._child.stdout.close()
            self._child.wait()
        atexit.unregister(self.close)

    def _convert(self, action: str, service: str, name: str, body: bytes) -> bytes:
        args = json.dumps([action, service, name]).encode()
        with self._lock:
            self._child.stdin.write(struct.pack('>II', len(args), len(body)))
            self._child.stdin.write(args)
            self._child.stdin.write(body)
            self._child.stdin.flush()
            header = self._child.stdout.read(4)
            if len(header) != 4:
                raise RuntimeError(f'codec exited during {action} of {service}.{name}')
            size, = struct.unpack('>i', header)
            if size < 0:
                raise ValueError(f'codec refused {action} of {service}.{name}')
            result = self._child.stdout.read(size)
            if len(result) != size:
                raise RuntimeError('truncated fixture codec output')
            return result

    def encode(self, service: str, name: str, value: object) -> bytes:
        return self._convert('encode', service, name, json.dumps(value, ensure_ascii=False, allow_nan=False).encode())

    def decode(self, service: str, name: str, data: bytes) -> object:
        return json.loads(self._convert('decode', service, name, data))

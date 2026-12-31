"""Local projection through the executor's generated codecs. No credentials or HTTP in the child."""
from dataclasses import dataclass
import json
from pathlib import Path
import subprocess

MEDIA_TYPE = 'application/x-baboon-ueba'


def is_ueba(response):
    values = response.headers.get_all('Content-Type', [])
    return len(values) == 1 and values[0].strip().lower() == MEDIA_TYPE


@dataclass(frozen=True)
class IngestCodecs:
    node: Path
    workflow: Path
    project: Path

    def _convert(self, action, name, data, timeout):
        if not all(path.is_absolute() for path in (self.node, self.workflow, self.project)):
            raise ValueError('absolute executor paths required')
        result = subprocess.run([self.node, '--experimental-transform-types', '--import',
            self.workflow / 'resolve-live-generated.mjs', self.workflow / 'ingest_ueba.mjs', action, name],
            env={'LIVE_CODEC_PROJECT': str(self.project)}, cwd=self.workflow, input=data,
            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=timeout)
        if result.returncode or not result.stdout:
            raise ValueError('ingest UEBA conversion failed')
        return result.stdout

    def encode(self, name, value, timeout=10):
        data = json.dumps(value, ensure_ascii=False, allow_nan=False, separators=(',', ':')).encode()
        return self._convert('encode', name, data, timeout)

    def decode(self, name, body, timeout=10):
        return json.loads(self._convert('decode', name, body, timeout))

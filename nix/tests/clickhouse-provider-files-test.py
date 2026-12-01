#!/usr/bin/env python3
"""The ClickHouse provider's password files: what it reads, what it refuses and how it creates one.
Usage: clickhouse-provider-files-test.py PROVIDER"""
import importlib.util
import os
from pathlib import Path
import stat
import subprocess
import sys
import tempfile

spec = importlib.util.spec_from_file_location('provider', sys.argv[1])
p = importlib.util.module_from_spec(spec)
spec.loader.exec_module(p)
passed = []


def refused(reason, read):
    try:
        read()
    except p.ProviderError as failure:
        return str(failure) == reason
    return False


with tempfile.TemporaryDirectory(prefix='clickhouse-provider-files-') as name:
    root = Path(name)
    good = root / 'good'
    good.write_text('existing-value\n')
    good.chmod(0o600)
    reference = root / 'managed'
    reference.symlink_to(good)
    assert p.private_secret(reference) == 'existing-value' and p.private_secret(reference, create=True) == 'existing-value'
    assert good.read_text() == 'existing-value\n' and reference.is_symlink()
    passed += ['managed-symlink-target-read', 'existing-secret-preserved-with-permission-to-create']
    good.chmod(0o400)
    assert p.private_secret(good) == 'existing-value'
    passed.append('read-only-private-file-read')
    for mode in (0o440, 0o604, 0o640, 0o644, 0o660):
        good.chmod(mode)
        assert refused('credential must be a private regular file', lambda: p.private_secret(good))
        passed.append('reject-mode-' + oct(mode))
    for bad in [root / 'fifo', root / 'empty', root / 'directory', Path('/dev/null')]:
        if bad.name == 'fifo':
            os.mkfifo(bad, 0o600)
        elif bad.name == 'empty':
            bad.touch(mode=0o600)
        elif bad.name == 'directory':
            bad.mkdir()
        # Separate bounded child: a regression must fail the test, not hang CI.
        code = 'import importlib.util,sys; s=importlib.util.spec_from_file_location("p",sys.argv[1]); p=importlib.util.module_from_spec(s);s.loader.exec_module(p); p.private_secret(sys.argv[2])'
        result = subprocess.run([sys.executable, '-c', code, sys.argv[1], str(bad)], capture_output=True, timeout=5)
        assert result.returncode != 0
        passed.append('reject-' + bad.name)
    for label, raw in [('a-space', b'two words'), ('a-leading-space', b' word'), ('a-tab', b'a\tb'), ('a-second-line', b'a\nb'), ('a-carriage-return', b'a\r'),
            ('nul', b'a\0b'), ('latin-1', b'p\xe4ss'), ('utf-8', 'p\u00e4ss'.encode()), ('delete', b'a\x7f'), ('nothing', b''), ('a-newline-alone', b'\n'), ('too-many-bytes', b'x' * 4097)]:
        assert refused('credential must be nonempty bounded single-line visible ASCII', lambda: p.decode_secret(raw)), label
        passed.append('reject-password-of-' + label)
    every = bytes(range(0x21, 0x7f))
    assert p.decode_secret(every + b'\n') == every.decode() and p.decode_secret(b'x' * 4095 + b'\n') == 'x' * 4095
    passed.append('every-visible-ascii-character-and-the-bound-accepted')
    created = root / 'made' / 'secret'
    value = p.private_secret(created, create=True)
    assert len(value) == 64 and value.isascii() and created.read_text() == value + '\n'
    assert stat.S_IMODE(created.stat().st_mode) == 0o600 and stat.S_IMODE(created.parent.stat().st_mode) == 0o700
    assert [entry.name for entry in created.parent.iterdir()] == ['secret']
    assert p.private_secret(created, create=True) == value
    passed += ['created-private-with-its-directory-and-nothing-beside-it', 'created-once']
    dangling = root / 'made' / 'dangling'
    dangling.symlink_to(root / 'made' / 'absent')
    try:
        p.private_secret(dangling, create=True)
        raise AssertionError('a dangling reference was replaced or read')
    except OSError:
        pass
    assert dangling.is_symlink() and not (root / 'made' / 'absent').exists() and sorted(entry.name for entry in created.parent.iterdir()) == ['dangling', 'secret']
    passed.append('dangling-reference-neither-replaced-nor-followed')
assert len(passed) == len(set(passed))
print('PASS clickhouse provider password files:', len(passed), 'cases')

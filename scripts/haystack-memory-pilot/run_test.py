#!/usr/bin/env python3
"""Checks of the runner that need no session: what the export of a session's files keeps, and that an export which
fails leaves a record whose meta.json says so. Usage: run_test.py"""
import json
import os
import stat
import sys
import tempfile
from pathlib import Path

import run

FAILURES = []


def expect(name, got, expected):
    if got != expected: FAILURES.append(name)
    print(('FAIL ' if got != expected else 'ok   ') + name + (f' (got, expected) {(got, expected)}' if got != expected else ''))


def session(root, name):
    """The directories a finished session leaves, with files of every kind where the session could write."""
    directory = root / name
    for relative in ('out/initial', 'reqlog', 'home/work/project/__pycache__', 'home/.pi/agent/skills/one', 'tmp/deep', 'hs'):
        (directory / relative).mkdir(parents=True)
    for relative in ('out/store-final.json', 'out/initial/file', 'reqlog/requests.jsonl', 'home/work/project/file', 'home/work/project/__pycache__/file.pyc',
                     'home/.pi/agent/skills/one/SKILL.md', 'home/.pi/agent/AGENTS.md', 'tmp/deep/notes.md', 'hs/server.log'):
        (directory / relative).write_text(relative)
    os.symlink('file', directory / 'home/work/project/link')
    for relative, kind in (('home/work/project/daemon.sock', stat.S_IFSOCK), ('home/agent.sock', stat.S_IFSOCK), ('home/work/project/pipe', stat.S_IFIFO),
                           ('tmp/deep/pipe', stat.S_IFIFO), ('tmp/x.sock', stat.S_IFSOCK), ('reqlog/pipe', stat.S_IFIFO)):
        os.mknod(directory / relative, kind | 0o600)
    return directory


def listing(record):
    return sorted(str(path.relative_to(record)) for path in record.rglob('*') if not path.is_dir())


def main():
    with tempfile.TemporaryDirectory(prefix='hp-rt-', dir='/var/tmp') as root:
        root = Path(root)
        directory, record, meta = session(root, 'whole'), root / 'record-whole', {'scenario': 'x', 'exit': 0}
        run.export(directory, directory / 'home', record, meta)
        expect('export: regular files, directories and symbolic links are kept; sockets, FIFOs, caches and the installed skills are not', listing(record),
               ['haystack-server.log', 'home/.pi/agent/AGENTS.md', 'home/work/project/file', 'home/work/project/link', 'initial/file', 'meta.json',
                'requests/requests.jsonl', 'store-final.json', 'tmp/deep/notes.md'])
        expect('export: a symbolic link stays one', os.readlink(record / 'home/work/project/link'), 'file')
        expect('export: meta.json is the session\'s', json.loads((record / 'meta.json').read_text()), {'scenario': 'x', 'exit': 0})

        directory, record, meta = session(root, 'broken'), root / 'record-broken', {'scenario': 'x', 'exit': 0}
        (directory / 'tmp/deep/notes.md').unlink()
        (directory / 'tmp/deep/pipe').unlink()
        (directory / 'tmp/x.sock').unlink()
        (directory / 'tmp/deep').rmdir()
        (directory / 'tmp').rmdir()
        run.export(directory, directory / 'home', record, meta)
        written = json.loads((record / 'meta.json').read_text())
        expect('export: a copy that fails does not raise, and meta.json names it', written.get('instrumentError', '')[:len('export: FileNotFoundError')], 'export: FileNotFoundError')
        expect('export: what was copied before the failure stays', (record / 'home/work/project/file').read_text(), 'home/work/project/file')

        directory, record, meta = session(root, 'twice'), root / 'record-twice', {'scenario': 'x', 'instrumentError': 'RuntimeError(\'the session\')'}
        (directory / 'hs/server.log').unlink()
        os.mknod(directory / 'hs/server.log', stat.S_IFSOCK | 0o600)
        run.export(directory, directory / 'home', record, meta)
        written = json.loads((record / 'meta.json').read_text())
        expect('export: an earlier failure of the instrument is kept beside it', written['instrumentError'][:len('RuntimeError(\'the session\'); export: ')], 'RuntimeError(\'the session\'); export: ')
    print(f'{len(FAILURES)} failed')
    sys.exit(1 if FAILURES else 0)


if __name__ == '__main__':
    main()

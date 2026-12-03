#!/usr/bin/env python3
"""Resolves the store paths the pilot's sandbox exposes and writes them, with their closure, to a runtime file.

Usage: runtime.py REPOSITORY RUNTIME.json PI_PACKAGE GATEWAY_EXTENSION
  REPOSITORY          a checkout of this repository (its flake lock pins nixpkgs and builds the Haystack packages)
  PI_PACKAGE          store path of the Pi package the subject runs (bin/pi), as installed on the host
  GATEWAY_EXTENSION   store path of the provider extension that registers the subject's model

The closure is what `nix-store --query --requisites` gives for these paths: the only part of /nix/store a subject
can read. The file records the SHA-256 of the sorted closure list; every run's meta names it.
"""
import hashlib
import json
import subprocess
import sys
from pathlib import Path

NIXPKGS_TOOLS = ['bash', 'coreutils', 'gitMinimal', 'python3', 'gnugrep', 'gnused', 'gawk', 'findutils', 'diffutils',
                 'curl', 'jq', 'less', 'which', 'gnutar', 'gzip', 'ripgrep', 'procps', 'hostname', 'file', 'xxd', 'getent']
REPOSITORY_PACKAGES = {'haystack': 'haystack', 'haystackCli': 'haystack-cli', 'fixtureTools': 'service-test-fixture-tools'}
STORE_PATH_LENGTH = len('/nix/store/') + 32


def build(repository, *references):
    out = subprocess.run(['nix', 'build', '--no-link', '--print-out-paths', '--inputs-from', repository, *references],
                         check=True, capture_output=True, text=True, cwd=repository).stdout.split()
    return out


def first_output(paths, name):
    """The output that holds bin/ among the outputs nix printed for one package (man and doc outputs are dropped)."""
    with_bin = [path for path in paths if (Path(path) / 'bin').is_dir()]
    if len(with_bin) != 1: raise SystemExit(f'{name}: expected one output with bin/, got {paths}')
    return with_bin[0]


def main():
    repository, target, pi_package, gateway = sys.argv[1:]
    tools = {name: first_output(build(repository, f'nixpkgs#{name}'), name) for name in NIXPKGS_TOOLS}
    packages = {key: build(repository, f'.#{attribute}')[0] for key, attribute in REPOSITORY_PACKAGES.items()}
    for path in (pi_package, gateway):
        if not Path(path).is_dir() or len(path) <= STORE_PATH_LENGTH: raise SystemExit(f'not a store path: {path}')
    # The subject's side: the tools, Pi, the provider extension and the Haystack client. The server and the fixture
    # tools run outside the sandbox and are not part of the closure.
    exposed = [*tools.values(), pi_package, gateway, packages['haystackCli']]
    closure = sorted(set(subprocess.run(['nix-store', '--query', '--requisites', *exposed], check=True,
                                        capture_output=True, text=True).stdout.split()))
    commit = subprocess.run(['git', 'rev-parse', 'HEAD'], check=True, capture_output=True, text=True, cwd=repository).stdout.strip()
    record = {'repositoryCommit': commit, 'tools': tools, 'pi': pi_package, 'gateway': gateway, **packages,
              'closure': closure, 'closureSha256': hashlib.sha256('\n'.join(closure).encode()).hexdigest()}
    Path(target).write_text(json.dumps(record, indent=1) + '\n')
    print(f'{len(closure)} store paths, closure {record["closureSha256"][:16]}')


if __name__ == '__main__':
    main()

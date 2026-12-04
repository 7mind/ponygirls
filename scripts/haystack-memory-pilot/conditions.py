#!/usr/bin/env python3
"""Builds the two conditions as agent directories (what a subject finds in ~/.pi/agent).

Usage: conditions.py REPOSITORY BASE_COMMIT OUTPUT_DIR
  REPOSITORY    a checkout of this repository with the texts of phase 0 in their shipped places
  BASE_COMMIT   the commit condition A is read from with `git show`. A commit before phase 0 (the pilot: 9ff3ffe0d)
                gives the present text as described below. A commit that has the shipped files of phase 0 gives a
                condition A assembled from them exactly as B is: the comparison of two versions of the phase-0
                text (the follow-up), in which only what differs between the commit and the working tree differs.

Both conditions are a host that has Haystack and neither Manure nor Chronicle. Each is assembled from the files the
Home Manager modules render: the general context (nix/pkg/llm-contexts/general-context.nix, evaluated by Nix), the
Haystack section, the operating manual (pi-context.md), the skills, and the MCP entry of the Haystack server.
  A  BASE_COMMIT: the Haystack section is the context string of nix/hm/haystack.nix; the 17 skills of
     nix/pkg/llm-skills; the server behind tool_search. Its listing line is the first line of the server's
     `instructions` (present-listing.txt), which Pi shows once the server has connected; it is given as the
     description so that the first request of a non-interactive session has it too. run.py compares the file with
     what each run's server sends.
  B  the working tree: nix/hm/haystack/context.md, nix/hm/haystack/skills/*.md beside the skills of
     nix/pkg/llm-skills, nix/hm/haystack/listing.txt as the description, the three read tools declared.
The activity project is `agent-activity` in both. OUTPUT_DIR/manifest.json holds the SHA-256 of every file.
"""
import hashlib
import json
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
ACTIVITY_PROJECT = 'agent-activity'
PLACEHOLDER = '${activityProjectId}'
SECTION_SEPARATOR = '\n\n'
SETTINGS = {
    'extensions': ['-builtin:codemode'], 'defaultProjectTrust': 'always', 'enableInstallTelemetry': False,
    'hideThinkingBlock': True, 'compaction': {'enabled': True, 'keepRecentTokens': 20000, 'reserveTokens': 100000},
    'retry': {'enabled': True, 'maxRetries': 4, 'baseDelayMs': 2000, 'maxAgentDelayMs': 60000,
              'provider': {'maxRetries': 2, 'maxRetryDelayMs': 10000}},
}
READ_TOOLS = ('get', 'search', 'retrieve')
GENERAL_EXPRESSION = ('let lib = (builtins.getFlake (toString {flake})).inputs.nixpkgs.lib; g = import {file}; in '
                      'lib.concatStringsSep "\\n" ([ g.preamble ] ++ map (s: if s.fragments == [ ] then s.text else '
                      's.heading + lib.concatMapStrings (f: f.text) s.fragments) g.sections)')


class Tree:
    """Files of the repository: of the working tree, or of a commit."""

    def __init__(self, repository, commit=None):
        self.repository, self.commit = Path(repository), commit

    def read(self, relative):
        if self.commit is None: return (self.repository / relative).read_text()
        return subprocess.run(['git', 'show', f'{self.commit}:{relative}'], cwd=self.repository, check=True, capture_output=True, text=True).stdout

    def has(self, relative):
        if self.commit is None: return (self.repository / relative).exists()
        return subprocess.run(['git', 'cat-file', '-e', f'{self.commit}:{relative}'], cwd=self.repository, capture_output=True).returncode == 0

    def names(self, relative):
        if self.commit is None: return sorted(path.name for path in (self.repository / relative).iterdir())
        out = subprocess.run(['git', 'ls-tree', '--name-only', f'{self.commit}:{relative}'], cwd=self.repository, check=True, capture_output=True, text=True).stdout
        return sorted(out.split())

    def general_context(self, scratch):
        """The general context as nix/pkg/llm-contexts/default.nix assembles it."""
        source = scratch / f'general-context-{self.commit or "tree"}.nix'
        source.write_text(self.read('nix/pkg/llm-contexts/general-context.nix'))
        expression = GENERAL_EXPRESSION.format(flake=self.repository, file=source)
        return subprocess.run(['nix', 'eval', '--raw', '--impure', '--expr', expression], check=True, capture_output=True, text=True).stdout.rstrip('\n')

    def repository_skills(self):
        base = 'nix/pkg/llm-skills/skills'
        return {name: '---\n' + self.read(f'{base}/{name}/meta.yaml') + '---\n\n' + self.read(f'{base}/{name}/content.md') for name in self.names(base)}


def inline_haystack_section(tree):
    """The context string of nix/hm/haystack.nix as Home Manager renders it, with the activity project filled in."""
    source = tree.read('nix/hm/haystack.nix')
    start = source.index("context = [''") + len("context = [''")
    lines = source[start:source.index("''];", start)].split('\n')
    indent = min(len(line) - len(line.lstrip(' ')) for line in lines if line.strip())
    text = '\n'.join(line[indent:] if line.strip() else '' for line in lines).strip('\n') + '\n'
    return filled(text.replace("''${", '${').replace("'''", "''"))


def filled(text):
    if PLACEHOLDER not in text: raise SystemExit('the Haystack section does not name the activity project')
    text = text.replace(PLACEHOLDER, ACTIVITY_PROJECT)
    if '${' in text: raise SystemExit('unfilled placeholder in the Haystack section')
    return text


def mcp(description, direct):
    server = {'url': 'http://127.0.0.1:${HAYSTACK_PORT}/mcp', 'headers': {'Authorization': 'Bearer ${HAYSTACK_TOKEN}'}, 'exposure': 'deferred',
              'description': description}
    if direct: server['toolExposure'] = {name: 'direct' for name in direct}
    return {'mcpServers': {'haystack': server}}


SHIPPED = 'nix/hm/haystack'


def inline_condition(tree, scratch):
    """The agent directory of a commit before phase 0: the section is the context string of the module."""
    return {'AGENTS.md': tree.general_context(scratch) + SECTION_SEPARATOR + inline_haystack_section(tree),
            'APPEND_SYSTEM.md': tree.read('nix/pkg/llm-contexts/pi-context.md'), 'skills': tree.repository_skills(),
            'mcp.json': mcp((HERE / 'present-listing.txt').read_text().strip(), ())}


def shipped_condition(tree, scratch):
    """The agent directory of a tree that has the files of phase 0: section, listing line and skills from them."""
    module_skills = {name.removesuffix('.md'): tree.read(f'{SHIPPED}/skills/{name}') for name in tree.names(f'{SHIPPED}/skills')}
    return {'AGENTS.md': tree.general_context(scratch) + SECTION_SEPARATOR + filled(tree.read(f'{SHIPPED}/context.md')),
            'APPEND_SYSTEM.md': tree.read('nix/pkg/llm-contexts/pi-context.md'), 'skills': {**tree.repository_skills(), **module_skills},
            'mcp.json': mcp(tree.read(f'{SHIPPED}/listing.txt').strip(), READ_TOOLS)}


def build(repository, base, output):
    output.mkdir(parents=True, exist_ok=True)
    before, after = Tree(repository, base), Tree(repository)
    conditions = {
        'A': shipped_condition(before, output) if before.has(f'{SHIPPED}/context.md') else inline_condition(before, output),
        'B': shipped_condition(after, output),
    }
    for scratch in output.glob('general-context-*.nix'): scratch.unlink()
    manifest = {'base': base}
    for name, condition in conditions.items():
        files = {'AGENTS.md': condition['AGENTS.md'], 'APPEND_SYSTEM.md': condition['APPEND_SYSTEM.md'],
                 'settings.json': json.dumps(SETTINGS, indent=1) + '\n', 'mcp.json': json.dumps(condition['mcp.json'], indent=1) + '\n'}
        files.update({f'skills/{skill}/SKILL.md': text for skill, text in condition['skills'].items()})
        for relative, text in files.items():
            path = output / name / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text)
        manifest[name] = {relative: {'sha256': hashlib.sha256(text.encode()).hexdigest(), 'characters': len(text)} for relative, text in sorted(files.items())}
    (output / 'manifest.json').write_text(json.dumps(manifest, indent=1) + '\n')
    return manifest


if __name__ == '__main__':
    manifest = build(Path(sys.argv[1]), sys.argv[2], Path(sys.argv[3]))
    for name in ('A', 'B'):
        files = manifest[name]
        print(name, len(files), 'files;', {relative: entry['characters'] for relative, entry in files.items() if not relative.startswith('skills/')},
              'skills', sum(1 for relative in files if relative.startswith('skills/')))

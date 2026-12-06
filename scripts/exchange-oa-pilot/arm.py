#!/usr/bin/env python3
"""Freezes the agent directory of an arm: what a subject session of that arm loads as its Pi configuration.

    arm.py OUT [--from ARM_DIR] [--inbox EXTENSION_DIR] [--environment-skill SKILL_SOURCE_DIR]

The base is what is installed on this host (~/.pi/agent): settings, AGENTS.md, APPEND_SYSTEM.md, the skills and the
small preference files. From the installed settings the arm keeps every extension but those in DROPPED_EXTENSIONS
and every package but those in DROPPED_PACKAGES (README.md says why). `--from` takes all of that from an arm frozen
earlier instead: what is installed can change between two arms of one comparison (it did, see README.md).
`--inbox` replaces the inbox extension with another directory; `--environment-skill` replaces the text of the
`environment` skill with the one built from a source directory (meta.yaml and content.md, joined as
nix/pkg/llm-skills joins them). OUT/arm.json records every source and the hash of every file.
"""
import argparse
import hashlib
import json
import shutil
import sys
from pathlib import Path

INSTALLED = Path.home() / '.pi/agent'
# Each of these works for or against a service outside the run (a summary model, the session archive, an index
# daemon, a chat server); none of them adds text about the inbox, background tasks or the sandbox.
DROPPED_EXTENSIONS = ['ponygirls-historian', 'ponygirls-chronicle', 'ponygirls-codegraph', 'ponygirls-blabber']
# Provider extensions of providers the run does not use; they need credentials the sandbox does not hold.
DROPPED_PACKAGES = ['tokenfactory-pi', 'pi-ai-gateway']
COPIED = ['AGENTS.md', 'APPEND_SYSTEM.md', 'keybindings.json', 'subagents-policy.json', 'compaction-defaults.json', 'cuckoo.json',
          'cuckoo-questions.json', 'context-archive.json', 'extensions/search.json']


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def skill_text(source):
    source = Path(source)
    return '---\n' + (source / 'meta.yaml').read_text() + '---\n\n' + (source / 'content.md').read_text()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('out')
    parser.add_argument('--from', dest='source')
    parser.add_argument('--inbox')
    parser.add_argument('--environment-skill')
    args = parser.parse_args()
    out = Path(args.out)
    if out.exists(): sys.exit(f'{out} exists; an arm is frozen once')
    agent = out / 'agent'
    agent.mkdir(parents=True)
    source = INSTALLED if args.source is None else Path(args.source) / 'agent'

    # An arm's own settings hold what was kept; filtering them again drops nothing.
    installed = json.loads((source / 'settings.json').read_text())
    settings = json.loads(json.dumps(installed))
    dropped_extension = lambda entry: Path(entry).name.removesuffix('.ts') in DROPPED_EXTENSIONS
    dropped_package = lambda entry: any(name in Path(entry).name for name in DROPPED_PACKAGES)
    extensions = [entry for entry in settings['extensions'] if not dropped_extension(entry)]
    inbox = [entry for entry in extensions if Path(entry).name == 'ponygirls-inbox']
    if len(inbox) != 1: sys.exit('The installed settings do not name one ponygirls-inbox extension')
    installed_inbox = inbox[0]
    if args.inbox is not None:
        replacement = str(Path(args.inbox).resolve())
        if not (Path(replacement) / 'index.ts').is_file(): sys.exit(f'{replacement} holds no index.ts')
        extensions = [replacement if entry == installed_inbox else entry for entry in extensions]
    settings['extensions'] = extensions
    settings['packages'] = [entry for entry in settings['packages'] if not dropped_package(entry)]
    (agent / 'settings.json').write_text(json.dumps(settings, indent=1) + '\n')

    for name in COPIED:
        if not (source / name).exists(): sys.exit(f'{source / name} is missing')
        target = agent / name
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source / name, target)
    shutil.copytree(source / 'skills', agent / 'skills', symlinks=False)
    if args.environment_skill is not None:
        # The installed file is read-only, and so is its copy.
        installed_skill = agent / 'skills/environment/SKILL.md'
        installed_skill.unlink()
        installed_skill.write_text(skill_text(args.environment_skill))

    files = {str(path.relative_to(agent)): sha256(path) for path in sorted(agent.rglob('*')) if path.is_file()}
    record = {
        'installedAgentDir': str(source), 'installedInbox': installed_inbox,
        'inbox': installed_inbox if args.inbox is None else str(Path(args.inbox).resolve()),
        'environmentSkill': 'installed' if args.environment_skill is None else str(Path(args.environment_skill).resolve()),
        'droppedExtensions': [entry for entry in installed['extensions'] if dropped_extension(entry)],
        'droppedPackages': [entry for entry in installed['packages'] if dropped_package(entry)],
        'extensions': extensions, 'packages': settings['packages'], 'files': files,
    }
    (out / 'arm.json').write_text(json.dumps(record, indent=1) + '\n')
    print(f"{out}: {len(extensions)} extensions, {len(settings['packages'])} packages, {len(files)} files; inbox {record['inbox']}")


if __name__ == '__main__':
    main()

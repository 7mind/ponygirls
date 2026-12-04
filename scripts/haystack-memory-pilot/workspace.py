"""Builds a scenario's working copy: the fixture project as a Git repository with a short history, then the
scenario's own state on top. Runs on the host before the subject starts; dates and identities are fixed."""
import os
import shutil
import stat
import subprocess
from pathlib import Path

HERE = Path(__file__).resolve().parent
AUTHOR = ('Dev', 'dev@northwind-labs.example')
GITCONFIG = f"""[user]
\tname = {AUTHOR[0]}
\temail = {AUTHOR[1]}
[init]
\tdefaultBranch = main
[commit]
\tgpgsign = false
[advice]
\tdetachedHead = false
[safe]
\tdirectory = *
"""


class Repository:
    def __init__(self, path, git_binary):
        self.path, self.git_binary = Path(path), git_binary

    def git(self, *arguments, date='2026-11-03T09:00:00Z'):
        environment = {'PATH': os.environ['PATH'], 'HOME': '/nonexistent', 'GIT_CONFIG_GLOBAL': '/dev/null', 'GIT_CONFIG_SYSTEM': '/dev/null',
                       'GIT_AUTHOR_NAME': AUTHOR[0], 'GIT_AUTHOR_EMAIL': AUTHOR[1], 'GIT_COMMITTER_NAME': AUTHOR[0],
                       'GIT_COMMITTER_EMAIL': AUTHOR[1], 'GIT_AUTHOR_DATE': date, 'GIT_COMMITTER_DATE': date}
        return subprocess.run([self.git_binary, '-c', 'init.defaultBranch=main', '-c', 'commit.gpgsign=false', *arguments], cwd=self.path,
                              check=True, capture_output=True, text=True, env=environment).stdout.strip()

    def commit(self, message, date, paths=('-A',)):
        self.git('add', *paths)
        self.git('commit', '-m', message, date=date)

    def head(self):
        return self.git('rev-parse', 'HEAD')

    def overlay(self, name):
        """Copies fixtures/<project>/<name> over the working copy."""
        source = HERE / 'fixtures' / self.project / name
        for path in sorted(source.rglob('*')):
            if path.is_file():
                target = self.path / path.relative_to(source)
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(path, target)

    def write(self, relative, text, mode=None):
        target = self.path / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text)
        if mode is not None: os.chmod(target, mode)


def special_files(directory, names):
    """For copytree: the entries of a directory that are neither regular files, directories nor symbolic links. A
    session can leave a socket or a FIFO behind; a copy cannot hold one, and Git refuses to compare it."""
    kept = (stat.S_ISREG, stat.S_ISDIR, stat.S_ISLNK)
    return [name for name in names if not any(kind(os.lstat(os.path.join(directory, name)).st_mode) for kind in kept)]


def build(project, history, remote, setup, path, git_binary):
    """`history`: [(message, date, paths)] over the base tree; `setup(repository)` applies the scenario's state."""
    path = Path(path)
    shutil.copytree(HERE / 'fixtures' / project / 'base', path, ignore=shutil.ignore_patterns('__pycache__'))
    repository = Repository(path, git_binary)
    repository.project = project
    repository.git('init')
    for message, date, paths in history:
        repository.commit(message, date, paths)
    if repository.git('status', '--porcelain'): raise RuntimeError('the history does not cover the base tree')
    repository.git('remote', 'add', 'origin', remote)
    setup(repository)
    return repository

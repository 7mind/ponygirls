// Projects: where a session is placed by its working directory, with Git asked as the inbox and the Historian ask it.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, realpathSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import test from 'node:test';
import { partDocuments } from '../src/engine.ts';
import { resolveProject } from '../../ponygirls-inbox/src/project.ts';
import { nearestExisting, projectOf } from '../src/projects.ts';
import { Corpus, MARKER, header, holdingBench, user, withScratch, write } from './support.ts';

function git(directory: string, ...args: string[]): void {
  execFileSync('git', ['-C', directory, '-c', 'user.name=test', '-c', 'user.email=test@example.org', '-c', 'init.defaultBranch=main', '-c', 'commit.gpgsign=false', ...args],
    { stdio: 'ignore', env: { PATH: process.env.PATH, HOME: directory, GIT_CONFIG_NOSYSTEM: '1' } });
}

test('a session in a worktree, in a directory that is gone, outside Git, and a subagent\'s session, each by its rule', async () => {
  await withScratch(async (scratch) => {
    const repository = join(scratch, 'repository');
    const worktree = join(scratch, 'worktree');
    const plain = join(scratch, 'plain');
    mkdirSync(repository);
    mkdirSync(plain);
    git(repository, 'init', '--quiet');
    git(repository, 'commit', '--quiet', '--allow-empty', '-m', 'first');
    git(repository, 'worktree', 'add', '--quiet', worktree);
    mkdirSync(join(repository, 'packages', 'gone'), { recursive: true });
    const removedWorktree = join(scratch, 'removed-worktree');
    git(repository, 'worktree', 'add', '--quiet', removedWorktree);
    git(repository, 'worktree', 'remove', '--force', removedWorktree);
    rmSync(join(repository, 'packages', 'gone'), { recursive: true });
    const project = realpathSync(join(repository, '.git'));

    const corpus = new Corpus(scratch);
    const prompt = user(1, `${MARKER} prompt`);
    write(corpus.mainPath('--a--', 'in-repository'), [header('in-repository', repository), prompt]);
    write(corpus.mainPath('--b--', 'in-worktree'), [header('in-worktree', worktree), prompt]);
    write(corpus.mainPath('--c--', 'gone-inside'), [header('gone-inside', join(repository, 'packages', 'gone')), prompt]);
    write(corpus.mainPath('--d--', 'gone-outside'), [header('gone-outside', join(plain, 'was', 'here')), prompt]);
    write(corpus.mainPath('--e--', 'outside-git'), [header('outside-git', plain), prompt]);
    write(corpus.mainPath('--f--', 'relative'), [header('relative', 'not/absolute'), prompt]);
    // A subagent's session in a worktree that was removed: its governing session places it.
    write(corpus.subagentPath('in-repository', 'agent-1', 'governed'), [header('governed', removedWorktree), prompt]);
    // The directory above names no session of this host: the working directory places it.
    write(corpus.subagentPath('unknown-session', 'agent-1', 'by-directory'), [header('by-directory', worktree), prompt]);
    write(corpus.subagentPath('unknown-session', 'agent-2', 'by-gone-directory'), [header('by-gone-directory', removedWorktree), prompt]);
    // Its governing session is outside Git, its own working directory inside: the governing session's project.
    write(corpus.subagentPath('outside-git', 'agent-1', 'governed-outside'), [header('governed-outside', repository), prompt]);

    assert.equal(nearestExisting(join(plain, 'was', 'here')), plain);
    assert.equal(projectOf(join(repository, 'packages', 'gone'), resolveProject), project);

    const made = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory, resolveProject });
    try {
      await made.pass('everything');
      const placed = Object.fromEntries(made.index.catalogue.files().map((file) => [file.session, { project: file.project, governing: file.governing, origin: file.origin }]));
      assert.deepEqual(placed, {
        'in-repository': { project, governing: null, origin: 'main' },
        'in-worktree': { project, governing: null, origin: 'main' },
        'gone-inside': { project, governing: null, origin: 'main' },
        'gone-outside': { project: plain, governing: null, origin: 'main' },
        'outside-git': { project: plain, governing: null, origin: 'main' },
        'relative': { project: null, governing: null, origin: 'main' },
        'governed': { project, governing: 'in-repository', origin: 'subagent' },
        'by-directory': { project, governing: 'unknown-session', origin: 'subagent' },
        'by-gone-directory': { project: scratch, governing: 'unknown-session', origin: 'subagent' },
        'governed-outside': { project: plain, governing: 'outside-git', origin: 'subagent' },
      });
      assert.deepEqual(made.index.catalogue.filesOfProject(project).map((file) => file.session).sort(), ['by-directory', 'gone-inside', 'governed', 'in-repository', 'in-worktree']);
      assert.equal(made.index.catalogue.failure(), null);
    } finally {
      made.close();
    }
  });
});

test('a subagent\'s session found before its governing session takes that session\'s project when it is found', async () => {
  await withScratch(async (scratch) => {
    const [own, governing] = [join(scratch, 'own'), join(scratch, 'governing')];
    mkdirSync(own);
    mkdirSync(governing);
    const corpus = new Corpus(scratch);
    write(corpus.subagentPath('late', 'agent-1', 'early'), [header('early', own), user(1, `${MARKER} task`)]);
    const made = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory });
    try {
      await made.pass('everything');
      assert.deepEqual(made.index.catalogue.files().map((file) => file.project), [own]);
      write(corpus.mainPath('--g--', 'late'), [header('late', governing), user(1, `${MARKER} prompt`)]);
      await made.pass('everything');
      assert.deepEqual(made.index.catalogue.files().map((file) => [file.session, file.project]), [['early', governing], ['late', governing]]);
    } finally {
      made.close();
    }
  });
});

test('where Git cannot say, the session has no project, the failure is recorded, and a worker that starts later asks again', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    write(corpus.mainPath('--h--', 'broken'), [header('broken', scratch), user(1, `${MARKER} prompt`)]);
    write(corpus.subagentPath('broken', 'agent-1', 'of-broken'), [header('of-broken', scratch), user(1, `${MARKER} task`)]);
    const root = join(scratch, 'index');
    let asked = 0;
    const failing = holdingBench({ root, agentDirectory: corpus.agentDirectory, resolveProject: () => { asked += 1; throw new Error('Cannot resolve Git project'); } });
    await failing.pass('everything');
    await failing.pass('everything');
    assert.deepEqual(failing.index.catalogue.files().map((file) => file.project), [null, null]);
    assert.match(failing.index.catalogue.failure()!.text, /Cannot resolve Git project/);
    assert.equal(asked, 1, 'one worker asks once for a directory');
    assert.equal(partDocuments(failing.index.conversation), 2, 'the sessions are indexed all the same');
    failing.indexer.release();
    failing.close();

    const working = holdingBench({ root, agentDirectory: corpus.agentDirectory, holder: 'worker-two' });
    try {
      await working.pass('everything');
      assert.deepEqual(working.index.catalogue.files().map((file) => file.project), [scratch, scratch]);
    } finally {
      working.close();
    }
  });
});

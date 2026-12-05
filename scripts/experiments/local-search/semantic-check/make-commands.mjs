/**
 * Writes commands.json, the fixed list of commands whose output is the corpus, and corpus-digests.json. The list is
 * drawn once, by the protocol's seed, from the tree and the history of the base commit, and committed: the corpus
 * builder reads the list and never this script. A candidate becomes a command of the list when its output, in a
 * clean checkout, is a document within the bounds.
 *
 *   node make-commands.mjs
 */
import { execFileSync } from 'node:child_process';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

import { COMMANDS_FILE, DIGESTS_FILE, buildCorpus, cleanCheckout, digestsOf, outputOf, ownRepository } from './corpus.mjs';
import { Random, seedFor } from './random.mjs';
import { BASE_COMMIT, SEED } from './settings.mjs';

const SCRATCH_PREFIX = 'semantic-check-commands-';
const GIT_BUFFER_BYTES = 64 * 1024 * 1024;

/** Files an agent reads in full have a size within these bounds; larger ones are read by an excerpt. */
const READ_BYTES_FROM = 1_500;
const READ_BYTES_TO = 48_000;
const EXCERPT_BYTES_TO = 1_000_000;
const EXCERPT_LINES_FROM = 120;
const EXCERPT_LINES_TO = 240;
const EXCERPT_FIRST_LINE_BELOW = 600;
/** Generated sources and lock files are not read: nobody reads them, and they are numbers and hashes. */
const NOT_READ = /(^|\/)generated\/|(^|\/)[^/]*lock[^/]*\.json$|\.lock$|\.min\.js$/;

/** How many files of each class are read in full, and what kind of output a read of the class is. */
const READS = [
  { name: 'drafts', kind: 'prose', count: 90, matches: (path) => /^docs\/drafts\/.*\.md$/.test(path) },
  { name: 'other prose', kind: 'prose', count: 60, matches: (path) => /\.(md|txt)$/.test(path) && !path.startsWith('docs/drafts/') },
  { name: 'scala', kind: 'code', count: 90, matches: (path) => /\.scala$/.test(path) },
  { name: 'typescript', kind: 'code', count: 90, matches: (path) => /\.tsx?$/.test(path) },
  { name: 'python', kind: 'code', count: 40, matches: (path) => /\.py$/.test(path) },
  { name: 'javascript', kind: 'code', count: 35, matches: (path) => /\.(mjs|js|cjs)$/.test(path) },
  { name: 'nix', kind: 'code', count: 40, matches: (path) => /\.nix$/.test(path) },
  { name: 'shell', kind: 'code', count: 15, matches: (path) => /\.sh$/.test(path) },
  { name: 'sql', kind: 'code', count: 15, matches: (path) => /\.sql$/.test(path) },
  { name: 'configuration', kind: 'code', count: 20, matches: (path) => /\.(json|toml|yaml|yml)$/.test(path) },
];
const EXCERPTS = 50;
const KIND_OF_EXCERPT = (path) => (/\.(md|txt)$/.test(path) ? 'prose' : 'code');
const EXCERPT_OF = /\.(md|txt|scala|tsx?|py|mjs|js|nix|sh|sql)$/;

const LOG_RANGES = 30;
const LOG_RANGE_COMMITS = 8;
const ONE_LINE_RANGES = 15;
const ONE_LINE_RANGE_COMMITS = 60;
const SHOW_STATS = 40;
const DIFF_STATS = 20;
const DIFF_STAT_COMMITS_FROM = 15;
const DIFF_STAT_COMMITS_TO = 40;
const PATCHES = 40;
const PATH_DIFFS = 10;
const PATH_DIFF_COMMITS = 150;
const PATH_LOG_COMMITS = 30;
const SEARCHES = 70;
const LISTINGS = 45;
const LISTED_FILES_FROM = 12;
const LISTED_FILES_TO = 300;

const GIT = 'git --no-pager';
const LOG_FORM = '--no-color --no-decorate --date=iso-strict';
const STAT_FORM = '--no-color --stat=120';
const RG = 'rg --no-config --color never --no-heading --sort path';

/** Paths whose history an agent asks for. */
const HISTORY_PATHS = [
  'nix/pkg/pi-extensions/ponygirls-subagents', 'nix/pkg/pi-extensions/ponygirls-context-archive', 'nix/pkg/yolo', 'nix/hm', 'nix/tests',
  'chronicle/server', 'chronicle/web', 'haystack/server', 'manure', 'blabber/server', 'rites', 'ontology/server', 'shared/service-auth',
  'scripts/embedding-benchmark', 'flake.nix', 'AGENTS.md', 'docs/drafts',
];

/** Searches of the kind an agent makes: an identifier, with or without context, in the whole tree or a part. */
const SEARCH_CANDIDATES = [
  "-n 'sessionPreferences'", "-n 'openFirewall' nix", "-n -C 2 'CheckerIdentity'", "-n 'NativeSearchError'", "-n 'RootDirectories'",
  "-n 'DuplicateSessionCookie'", "-n -C 1 'decodeOperation'", "-n 'stateVersion'", "-n 'ChunkProvenance'", "-n 'validateManifest'",
  "-n 'PublicationUncertain'", "-n -C 2 'disableAdmission'", "-n 'ProviderBackoff'", "-n 'waitForText'", "-n 'headRevision'",
  "-n -C 3 'CleanupOverBudget'", "-n 'GitRepository'", "-n 'ClickHouseWaitFailure'", "-n 'useNixStoreImage'", "-n 'discardPartial'",
  "-n 'ExtensionUIContext'", "-n 'gradeCheckpoint'", "-n 'maxEntries'", "-n 'JsonSupport'", "-n -C 2 'SearchIndexContract'",
  "-n 'ProblemPassageHttp'", "-n -C 2 'HistorianFixtures'", "-n 'CredentialEndpoint'", "-n 'oauthClients'", "-n 'ModelThinkingLevel'",
  "-n 'MemoryCollector'", "-n 'useFakeTimers'", "-n 'storageFailure'", "-n -C 3 'CacheControl'", "-n 'SupersessionPending'",
  "-n -C 1 'unsafeToFuture'", "-n 'ExternalPasswordSecret'", "-n 'hfTokenFile'", "-n 'MaximumTextLength'", "-n 'RateLimited'",
  "-n -C 2 'MaxQueryUnits'", "-n 'CodegraphSession'", "-n 'stripTerminalSequences'", "-n 'cacheReadTokens'", "-n 'maxRequestBodyBytes'",
  "-n 'routeWebSocket'", "-n 'searchDuckDuckGo'", "-n 'sessionTtlSeconds'", "-n 'documentsInOneRequest'", "-n -C 2 'rejectSymlinks'",
  "-n -C 2 'heartbeatInterval'", "-n -C 1 'includeTmuxWindow'", "-n 'discoverNativeEngines'", "-n 'EncoderIdentity'", "-n 'maxRetries'",
  "-n 'apiKeyFile'", "-n -C 2 'ResizeObserver'", "-n 'maxAttempts' -g '*.ts'", "-n -C 2 'ExecCondition'", "-n -C 3 'splitBatches'",
  "-n -i 'bubblewrap' -g '*.nix'", "-n 'TODO|FIXME' -g '*.scala'", "-n 'mkEnableOption' nix/hm", "-n -i 'deprecated' -g '*.md'",
  "-n 'throw new Error\\(' nix/pkg/pi-extensions/ponygirls-inbox", "-n 'registerTool\\(' nix/pkg/pi-extensions",
  "-n 'registerCommand\\(' nix/pkg/pi-extensions", "-n 'systemd\\.user\\.services' nix", "-n 'CREATE TABLE' -g '*.sql' chronicle",
  "-n 'CREATE INDEX' -g '*.sql'", "-n '^def test_' -g '*.py' scripts/embedding-benchmark", "-n 'writeShellApplication' nix",
  "-l 'ClickHouse' -g '*.scala'", "-c 'import ' -g '*.ts' nix/pkg/pi-extensions/ponygirls-subagents",
  "-n 'process\\.env\\.' -g '!*.test.*' nix/pkg/pi-extensions", "-n 'setTimeout\\(' nix/pkg/pi-extensions/ponygirls-bg-tasks", "-n -w 'fsync'",
  "-n 'AbortSignal\\.timeout'", "-n 'sha256' -g '*.nix' nix/pkg", "-n 'final case class .*Error' shared", "-n 'extends munit' haystack",
  "-n '@deprecated'", "-n -i 'reciprocal'", "-n 'nDCG' -g '*.md' docs/drafts", "-n 'sd-switch'", "-n 'XDG_RUNTIME_DIR'", "-n 'SIGTERM'",
  "-n 'ef_search'", "-n 'trigram'", "-n -i 'rate limit' -g '*.ts'",
];

const git = (repository, ...arguments_) => execFileSync('git', ['-C', repository, ...arguments_], { encoding: 'utf8', maxBuffer: GIT_BUFFER_BYTES });
const lines = (text) => text.split('\n').filter((line) => line.length > 0);
const quoted = (path) => `'${path.replaceAll("'", "'\\''")}'`;

/** The tracked files of the base commit with their sizes. */
function trackedFiles(repository) {
  return lines(git(repository, 'ls-tree', '-r', '-l', BASE_COMMIT)).map((line) => {
    const [facts, path] = line.split('\t');
    return { path, bytes: Number(facts.trim().split(/\s+/)[3]) };
  }).filter(({ path, bytes }) => Number.isFinite(bytes) && !/[^\x20-\x7e]/.test(path));
}

/** The first `count` candidates, in their order, whose output is a document; fewer is a failure. */
function accepted(place, kind, name, candidates, count) {
  const commands = [];
  for (const command of candidates) {
    if (commands.length === count) break;
    const output = outputOf(place, command);
    if (output.refused === undefined) commands.push({ kind, command });
  }
  if (commands.length < count) throw new Error(`${name}: ${commands.length} of ${count} commands give a document, from ${candidates.length} candidates`);
  console.log(`${name}: ${commands.length} commands from ${candidates.length} candidates`);
  return commands;
}

const repository = ownRepository();
const files = trackedFiles(repository).filter(({ path }) => !NOT_READ.test(path));
const firstParents = lines(git(repository, 'rev-list', '--first-parent', BASE_COMMIT));
const plainCommits = lines(git(repository, 'rev-list', '--no-merges', BASE_COMMIT));
const scratch = mkdtempSync(join(tmpdir(), SCRATCH_PREFIX));
const commands = [];
try {
  const place = cleanCheckout(repository, scratch, 'checkout');
  const draw = (name) => new Random(seedFor(SEED, name));

  // A file is in the first class that matches it, so no file is read twice.
  for (const { name, kind, count, matches } of READS) {
    const candidates = draw(`read ${name}`).shuffled(files.filter(({ path, bytes }) => matches(path) && bytes >= READ_BYTES_FROM && bytes <= READ_BYTES_TO));
    commands.push(...accepted(place, kind, `read ${name}`, candidates.map(({ path }) => `cat ${quoted(path)}`), count));
  }
  {
    const random = draw('excerpt');
    const candidates = random.shuffled(files.filter(({ path, bytes }) => EXCERPT_OF.test(path) && bytes > READ_BYTES_TO && bytes <= EXCERPT_BYTES_TO));
    for (const kind of ['prose', 'code']) {
      const ofKind = candidates.filter(({ path }) => KIND_OF_EXCERPT(path) === kind).map(({ path }) => {
        const first = 1 + random.below(EXCERPT_FIRST_LINE_BELOW);
        const count = EXCERPT_LINES_FROM + random.below(EXCERPT_LINES_TO - EXCERPT_LINES_FROM + 1);
        return `sed -n '${first},${first + count - 1}p' ${quoted(path)}`;
      });
      commands.push(...accepted(place, kind, `excerpt ${kind}`, ofKind, EXCERPTS / 2));
    }
  }
  {
    const random = draw('log');
    const starts = random.shuffled(firstParents.keys().toArray().filter((at) => at + ONE_LINE_RANGE_COMMITS < firstParents.length));
    const range = (at, commits) => `${firstParents[at + commits]}..${firstParents[at]}`;
    commands.push(...accepted(place, 'history', 'git log of a range', starts.slice(0, 3 * LOG_RANGES).map((at) => `${GIT} log ${LOG_FORM} --first-parent ${range(at, LOG_RANGE_COMMITS)}`), LOG_RANGES));
    commands.push(...accepted(place, 'history', 'git log --oneline of a range', starts.slice(3 * LOG_RANGES, 3 * LOG_RANGES + 3 * ONE_LINE_RANGES).map((at) => `${GIT} log --no-color --no-decorate --oneline --abbrev=12 ${range(at, ONE_LINE_RANGE_COMMITS)}`), ONE_LINE_RANGES));
    commands.push(...accepted(place, 'history', 'git log of a path', HISTORY_PATHS.map((path) => `${GIT} log --no-color --no-decorate --date=short --abbrev=12 --format='%h %ad %an: %s' -n ${PATH_LOG_COMMITS} ${BASE_COMMIT} -- ${quoted(path)}`), HISTORY_PATHS.length));
    const spans = random.shuffled(starts).map((at) => ({ at, commits: DIFF_STAT_COMMITS_FROM + random.below(DIFF_STAT_COMMITS_TO - DIFF_STAT_COMMITS_FROM + 1) }));
    commands.push(...accepted(place, 'history', 'git diff --stat', spans.slice(0, 3 * DIFF_STATS).map(({ at, commits }) => `${GIT} diff ${STAT_FORM} ${firstParents[at + commits]} ${firstParents[at]}`), DIFF_STATS));
    commands.push(...accepted(place, 'patch', 'git diff of a path', spans.slice(3 * DIFF_STATS).flatMap(({ at }, number) => number >= 4 * PATH_DIFFS ? [] : [`${GIT} diff --no-color ${firstParents[at + PATH_DIFF_COMMITS] ?? firstParents.at(-1)} ${firstParents[at]} -- ${quoted(HISTORY_PATHS[number % HISTORY_PATHS.length])}`]), PATH_DIFFS));
  }
  {
    const candidates = draw('show').shuffled(plainCommits);
    commands.push(...accepted(place, 'history', 'git show --stat', candidates.slice(0, 3 * SHOW_STATS).map((commit) => `${GIT} show ${STAT_FORM} --no-decorate --format=fuller --date=iso-strict ${commit}`), SHOW_STATS));
    commands.push(...accepted(place, 'patch', 'git show', candidates.slice(3 * SHOW_STATS, 3 * SHOW_STATS + 6 * PATCHES).map((commit) => `${GIT} show --no-color --no-decorate --date=iso-strict ${commit}`), PATCHES));
  }
  commands.push(...accepted(place, 'search', 'rg', SEARCH_CANDIDATES.map((candidate) => `${RG} ${candidate}`), SEARCHES));
  {
    const filesUnder = new Map();
    for (const { path } of trackedFiles(repository)) {
      const parts = path.split('/');
      for (let depth = 1; depth < parts.length; depth++) {
        const directory = parts.slice(0, depth).join('/');
        filesUnder.set(directory, (filesUnder.get(directory) ?? 0) + 1);
      }
    }
    const directories = draw('listing').shuffled([...filesUnder].filter(([, count]) => count >= LISTED_FILES_FROM && count <= LISTED_FILES_TO).map(([directory]) => directory).sort());
    const forms = [
      (directory) => `${GIT} ls-files ${quoted(directory)}`,
      (directory) => `find ${quoted(directory)} -type f | sort`,
      (directory) => `ls -1R ${quoted(directory)}`,
      (directory) => `${GIT} ls-files -z ${quoted(directory)} | xargs -0 wc -l`,
      (directory) => `find ${quoted(directory)} -maxdepth 2 | sort`,
    ];
    commands.push(...accepted(place, 'listing', 'listing', directories.slice(0, 6 * LISTINGS).map((directory, number) => forms[number % forms.length](directory)), LISTINGS));
  }
} finally {
  rmSync(scratch, { recursive: true, force: true });
}

const width = String(commands.length).length;
writeFileSync(COMMANDS_FILE, `${JSON.stringify(commands.map((command, number) => ({ id: `d${String(number + 1).padStart(width, '0')}`, ...command })), null, 1)}\n`);
writeFileSync(DIGESTS_FILE, `${JSON.stringify(digestsOf(buildCorpus()), null, 1)}\n`);
console.log(`${commands.length} commands written`);

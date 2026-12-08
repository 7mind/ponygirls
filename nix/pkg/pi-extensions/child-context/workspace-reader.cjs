const fs = require('node:fs');
const p = require('node:path');
const { workdir: allocatedCwd, corridor, groups, limit } = JSON.parse(fs.readFileSync(0, 'utf8'));
const MAX_PATHS = 128;
const MAX_BYTES = 128 * 1024;
const pathString = path => typeof path === 'string' && path.length > 0 && !path.includes('\0');
if (!Number.isSafeInteger(limit) || limit < 1 || limit > MAX_BYTES ||
    !Array.isArray(groups) || groups.length > 2 * MAX_PATHS + 1 || !groups.every(g => g && pathString(g.directory) && typeof g.required === 'boolean' &&
      Array.isArray(g.names) && g.names.length > 0 && g.names.length <= MAX_PATHS && g.names.every(name => pathString(name) &&
        !name.split(p.sep).includes('..') && !['.', '..', ''].includes(p.basename(name)))) ||
    groups.reduce((n, g) => n + g.names.length, 0) > MAX_PATHS * (MAX_PATHS + 2)) throw Error('Invalid workspace read');
const workdir = process.cwd();
if (!p.isAbsolute(allocatedCwd) || fs.realpathSync.native(allocatedCwd) !== workdir) throw Error('Effective workspace resource directory changed: ' + allocatedCwd);
const files = [];
const seen = new Set();
let bytes = 0;
function inside(path, dir) {
  const rel = p.relative(dir, path);
  return !p.isAbsolute(rel) && rel !== '..' && !rel.startsWith('..' + p.sep);
}
function enter(dir) {
  const components = dir.split(p.sep).filter(Boolean);
  if (components.length > MAX_PATHS) throw Error('Workspace resource path too deep');
  process.chdir(p.sep);
  for (const part of components) {
    const st = fs.lstatSync(part, { bigint: true });
    if (!st.isDirectory()) throw Error('Workspace resource directory is not a real directory: ' + dir);
    process.chdir(part);
    const here = fs.statSync('.', { bigint: true });
    if (st.ino !== here.ino || st.dev !== here.dev) throw Error('Workspace resource directory changed: ' + dir);
  }
}
function take(dir, name, scope) {
  const path = p.resolve(dir, name);
  if (path === dir || !inside(path, dir)) throw Error('Workspace resource path outside requested directory');
  let fd;
  try {
    const target = fs.realpathSync(path);
    if (!inside(target, scope)) return false;
    if (seen.has(path)) return true;
    enter(p.dirname(target));
    fd = fs.openSync(p.basename(target), fs.constants.O_RDONLY | fs.constants.O_NONBLOCK | fs.constants.O_NOFOLLOW);
  } catch (e) {
    if (['ENOENT', 'ELOOP', 'EACCES', 'ENOTDIR'].includes(e.code)) return false;
    throw e;
  }
  try {
    const st = fs.fstatSync(fd);
    if (!st.isFile()) return false;
    if (bytes + st.size > limit || files.length >= MAX_PATHS) throw Error('Workspace resource files exceed limit: ' + path);
    const buf = Buffer.alloc(st.size + 1);
    const n = fs.readSync(fd, buf, 0, buf.length, 0);
    if (n !== st.size) throw Error('Workspace resource file changed: ' + path);
    bytes += n;
    files.push({ path, content: buf.toString('utf8', 0, n) });
    seen.add(path);
    return true;
  } finally { fs.closeSync(fd); }
}
function verifiedDirectory(path, expected) {
  try {
    const real = fs.realpathSync.native(path);
    const st = fs.statSync(real, { bigint: true });
    return st.isDirectory() && String(st.dev) === expected.dev && String(st.ino) === expected.ino && String(st.birthtimeNs) === expected.birth ? real : null;
  } catch { return null; }
}
function readGroups(locations) {
  for (const { directory, names, required } of groups) {
    const places = directory === '.' ? [{ dir: workdir, scope: workdir }] : locations(directory);
    if (!names.some(name => places.some(({ dir, scope }) => take(dir, name, scope))) && required) throw Error('Required workspace resource unavailable');
  }
}
function corridorLocation(directory, first, last) {
  if (!p.isAbsolute(directory) || p.resolve(directory) !== directory || !inside(directory, first) || !inside(last, directory)) throw Error('Ineligible workspace directory');
  return [{ dir: directory, scope: first }];
}
if (corridor.kind === 'checkout' && corridor.ancestors) {
  const ancestors = new Map(corridor.ancestors.map(a => [a.identity.path, a]));
  const checks = new Map();
  readGroups(directory => {
    const ancestor = ancestors.get(directory);
    if (!ancestor) throw Error('Ineligible checkout directory');
    return ancestor.paths.flatMap(({ path, scope }) => {
      const dir = verifiedDirectory(path, ancestor.identity);
      if (dir === null) return [];
      const realScope = fs.realpathSync.native(scope);
      if (!inside(dir, realScope)) return [];
      checks.set(path, { dir, identity: ancestor.identity });
      return [{ dir, scope: realScope }];
    });
  });
  for (const [path, { dir, identity }] of checks) if (verifiedDirectory(path, identity) !== dir) throw Error('Workspace resource directory changed');
} else if (corridor.kind === 'checkout') {
  const top = fs.realpathSync.native(corridor.root);
  if (!inside(workdir, top)) throw Error('Workspace resource path outside project');
  readGroups(directory => corridorLocation(directory, top, workdir));
} else if (corridor.kind === 'access') {
  const access = corridor.directory;
  const verified = () => corridor.cwd === workdir && inside(access.path, workdir) && verifiedDirectory(access.path, access) === access.path;
  const valid = verified();
  if (valid) readGroups(directory => corridorLocation(directory, workdir, access.path));
  if (!valid || !verified()) {
    if (groups.some(g => g.required)) throw Error('Required workspace directory unavailable');
    files.length = 0;
  }
} else throw Error('Invalid workspace read corridor');
process.stdout.write(JSON.stringify(files));

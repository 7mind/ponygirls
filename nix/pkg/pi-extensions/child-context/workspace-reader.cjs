const fs = require('node:fs');
const p = require('node:path');
const { workdir: allocatedCwd, corridor, ancestorNames, relativeFiles, knownPaths, limit } = JSON.parse(fs.readFileSync(0, 'utf8'));
const MAX_PATHS = 128;
const MAX_BYTES = 128 * 1024;
const pathString = path => typeof path === 'string' && path.length > 0 && !path.includes('\0');
if (!Number.isSafeInteger(limit) || limit < 1 || limit > MAX_BYTES ||
    !Array.isArray(ancestorNames) || ancestorNames.length > MAX_PATHS || !ancestorNames.every(name => pathString(name) && p.basename(name) === name && name !== '.' && name !== '..') ||
    !Array.isArray(relativeFiles) || relativeFiles.length > MAX_PATHS || !relativeFiles.every(name => pathString(name) && !name.split(p.sep).includes('..') && !['.', '..', ''].includes(p.basename(name))) ||
    !Array.isArray(knownPaths) || !knownPaths.every(pathString)) throw Error('Invalid workspace read');
const workdir = process.cwd();
if (!p.isAbsolute(allocatedCwd) || fs.realpathSync.native(allocatedCwd) !== workdir) throw Error('Effective workspace resource directory changed: ' + allocatedCwd);
const files = [];
const seen = new Set(knownPaths);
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
function take(dir, name, required, scope) {
  const path = p.join(dir, name);
  if (!required && seen.has(path)) return true;
  let fd;
  try {
    const target = fs.realpathSync(path);
    if (!inside(target, scope)) {
      if (!required) return false;
      throw Error('Workspace resource link leaves the child working directory: ' + path);
    }
    if (seen.has(path)) return true;
    enter(p.dirname(target));
    fd = fs.openSync(p.basename(target), fs.constants.O_RDONLY | fs.constants.O_NONBLOCK | fs.constants.O_NOFOLLOW);
  } catch (e) {
    if (!required && ['ENOENT', 'ELOOP', 'EACCES', 'ENOTDIR'].includes(e.code)) return false;
    throw e;
  }
  try {
    const st = fs.fstatSync(fd);
    if (!st.isFile() && !required) return false;
    if (!st.isFile() || bytes + st.size > limit || files.length >= MAX_PATHS) throw Error('Workspace resource files exceed limit or are not regular files: ' + path);
    const buf = Buffer.alloc(st.size + 1);
    const n = fs.readSync(fd, buf, 0, buf.length, 0);
    if (n !== st.size) throw Error('Workspace resource file changed: ' + path);
    bytes += n;
    files.push({ path, content: buf.toString('utf8', 0, n).replace(/^\uFEFF/, '') });
    seen.add(path);
    return true;
  } finally { fs.closeSync(fd); }
}
function directory(spellings) {
  for (const name of ancestorNames) {
    if (spellings.some(({ dir, scope }) => take(dir, name, false, scope))) return;
  }
}
function chain(first, last, includeFirst) {
  if (!inside(last, first)) throw Error('Workspace resource path outside project');
  const pieces = p.relative(first, last).split(p.sep).filter(Boolean);
  if (pieces.length > MAX_PATHS) throw Error('Workspace resource path too deep');
  let dir = first;
  if (includeFirst) directory([{ dir, scope: first }]);
  for (const part of pieces) { dir = p.join(dir, part); directory([{ dir, scope: first }]); }
}
function verifiedDirectory(path, expected) {
  try {
    const real = fs.realpathSync.native(path);
    const st = fs.statSync(real, { bigint: true });
    return st.isDirectory() && String(st.dev) === expected.dev && String(st.ino) === expected.ino && String(st.birthtimeNs) === expected.birth ? real : null;
  } catch { return null; }
}
if (corridor.kind === 'checkout') {
  const { root, ancestors } = corridor;
  if (!pathString(root) || !p.isAbsolute(root)) throw Error('Invalid checkout root');
  if (ancestors !== undefined) {
    if (!Array.isArray(ancestors) || ancestors.length > MAX_PATHS) throw Error('Invalid checkout ancestry');
    for (const { identity, paths } of ancestors) {
      const spellings = paths.flatMap(({ path, scope }) => {
        const dir = verifiedDirectory(path, identity);
        if (dir === null) return [];
        const realScope = fs.realpathSync.native(scope);
        return inside(dir, realScope) ? [{ dir, scope: realScope }] : [];
      });
      directory(spellings);
    }
  } else chain(fs.realpathSync.native(root), workdir, true);
} else if (corridor.kind === 'access' && relativeFiles.length === 0) {
  const access = corridor.directory;
  const dir = verifiedDirectory(access.path, access);
  if (dir === access.path && inside(dir, workdir) && dir !== workdir) {
    chain(workdir, dir, false);
    if (verifiedDirectory(access.path, access) !== dir) files.length = 0;
  }
} else throw Error('Invalid workspace read corridor');
for (const name of relativeFiles) {
  const path = p.resolve(workdir, name);
  if (!inside(path, workdir) || path === workdir) throw Error('Invalid child-local file: ' + name);
  take(p.dirname(path), p.basename(path), true, workdir);
}
process.stdout.write(JSON.stringify(files));

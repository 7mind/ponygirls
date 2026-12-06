import { statSync } from 'node:fs';
import { dirname, isAbsolute } from 'node:path';

/** The directory itself where it exists, else its nearest ancestor that does. */
export function nearestExisting(directory: string): string {
  for (let candidate = directory; ; candidate = dirname(candidate)) {
    try { if (statSync(candidate).isDirectory()) return candidate; } catch { /* not there, or not to be entered: look above */ }
    if (dirname(candidate) === candidate) return candidate;
  }
}

/** The project of a session's working directory: what `resolve` (`resolveProject` of the inbox) says of the
 *  directory, or of its nearest ancestor that exists when it is gone. A working directory that is no absolute
 *  path has no project. `resolve` throws where Git cannot say; the caller records that. */
export function projectOf(cwd: string, resolve: (directory: string) => string): string | null {
  return isAbsolute(cwd) ? resolve(nearestExisting(cwd)) : null;
}

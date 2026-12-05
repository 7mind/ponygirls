/** Which directory "this project" is for the collector's exclusions. */
import { basename, dirname } from "node:path";

const GIT_DIRECTORY = ".git";

/**
 * The main checkout of the session's repository, also from a linked worktree: the directory that holds the
 * repository's common `.git` directory. Where `identity` (the project identity of `resolveProject`) is not a
 * directory of that name (outside a repository, a bare repository, a submodule), the session's working directory.
 */
export function collectedProject(cwd: string, identity: string): string {
  return basename(identity) === GIT_DIRECTORY ? dirname(identity) : cwd;
}

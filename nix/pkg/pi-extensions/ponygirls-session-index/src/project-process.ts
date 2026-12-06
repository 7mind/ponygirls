import { resolveProject } from '../../ponygirls-inbox/src/project.ts';
import { projectOf } from './projects.ts';

// The project of one working directory, told in a process of its own. Git is asked by a call that does not return
// before Git does; a process, with Git under it, can be ended at a bound, which a thread inside that call cannot.
// Loading this module answers the one directory it is sent: nothing imports it.

/** What the process answers with. */
export type ProjectReply = { readonly project: string | null } | { readonly failure: string };

process.once('message', (cwd: unknown) => {
  let reply: ProjectReply;
  try {
    if (typeof cwd !== 'string') throw new Error('no working directory was given');
    reply = { project: projectOf(cwd, resolveProject) };
  } catch (error) {
    reply = { failure: error instanceof Error ? error.message : String(error) };
  }
  if (process.send === undefined) process.exit(1);
  process.send(reply, () => process.exit(0));
});

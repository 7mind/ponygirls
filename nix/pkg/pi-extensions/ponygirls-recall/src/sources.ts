import { ARCHIVE } from './archive.ts';
import { BLABBER } from './blabber.ts';
import { CHRONICLE } from './chronicle.ts';
import { HAYSTACK } from './haystack.ts';
import { HISTORIAN } from './historian.ts';
import { MANURE } from './manure.ts';
import { SESSIONS } from './sessions.ts';
import type { RecallSource } from './source.ts';

/**
 * Every source, in the order of the answer's groups: the records of what was decided and learnt, then what
 * happened, then files and chat. Adding a source is adding its module and naming it here.
 */
export const SOURCES: readonly RecallSource[] = [HAYSTACK, HISTORIAN, SESSIONS, CHRONICLE, ARCHIVE, MANURE, BLABBER];

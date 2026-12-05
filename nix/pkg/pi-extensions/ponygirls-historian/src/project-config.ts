import {
  closeSync,
  constants,
  fstatSync,
  lstatSync,
  openSync,
  readFileSync,
  realpathSync,
} from 'node:fs';
import { dirname, join } from 'node:path';
import {
  CONFIG_DIR_NAME,
  type ExtensionContext,
} from '@earendil-works/pi-coding-agent';
import { object, text } from './model.ts';
import {
  mergedPreferences,
  parseModel,
  type EffectivePreferences,
  type StoredPreferences,
  type UnmergedPreferenceSnapshot,
} from './preferences.ts';
import type { SessionSettings } from './session-settings.ts';
import type { WorkerModel } from './worker.ts';

export interface ProjectClock {
  token(): string;
}

export type ConfigurationContext = Pick<
  ExtensionContext,
  'cwd' | 'isProjectTrusted' | 'sessionManager'
>;

export type ConfigurationSource =
  | 'default'
  | 'managed'
  | 'global'
  | 'project'
  | 'session';

export interface ProjectOverrides {
  enabled?: boolean;
  model?: WorkerModel;
  focus?: string;
  upload?: boolean;
}

export interface ProjectDocument extends ProjectOverrides {
  version: 1;
  enabledGeneration: string;
  revision: string;
}

export interface ProjectSnapshot {
  project: string;
  target: string;
  trusted: boolean;
  document: ProjectDocument | null;
}

/** A change of what capture depends on. */
export type CaptureChange =
  | { key: 'enabled'; op: 'set'; value: boolean }
  | { key: 'model'; op: 'set'; value: WorkerModel }
  | { key: 'focus'; op: 'set'; value: string }
  | {
      key: 'enabled' | 'model' | 'focus';
      op: 'inherit';
    };

/** A change of the switch for Chronicle summary uploads. */
export type UploadChange =
  | { key: 'upload'; op: 'set'; value: boolean }
  | { key: 'upload'; op: 'inherit' };

export type ProjectChange = CaptureChange | UploadChange;

export function isUploadChange(
  change: ProjectChange,
): change is UploadChange {
  return change.key === 'upload';
}

const CHANGE_KEYS = ['enabled', 'model', 'focus', 'upload'] as const;

/** The upload switch of a scope narrower than the global one. */
export interface ScopedUpload {
  enabled: boolean;
  source: 'project' | 'session';
}

export interface ScopedConfiguration
  extends Omit<
    EffectivePreferences,
    'enabledSource' | 'modelSource'
  > {
  enabledSource: 'global' | 'project' | 'session';
  modelSource: 'global' | 'project' | 'session';
  modelOrigin: ConfigurationSource;
  focusSource: ConfigurationSource;
  /** The upload switch of the session, else of the trusted project; null where neither holds one and the global one decides. */
  scopedUpload: ScopedUpload | null;
  projectSnapshot: ProjectSnapshot;
  boundaryKey: string;
}

function keys(
  value: Record<string, unknown>,
  allowed: readonly string[],
): void {
  for (const key of Object.keys(value)) {
    if (!allowed.includes(key)) {
      throw new Error(`Unknown Historian project setting: ${key}`);
    }
  }
}

function token(value: unknown): string {
  if (
    typeof value !== 'string' ||
    !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(value)
  ) {
    throw new Error('Invalid Historian project revision');
  }
  return value;
}

function nextProjectToken(clock: ProjectClock): string {
  return token(clock.token());
}

function boolean(value: unknown, name: 'enabled' | 'upload'): boolean {
  if (typeof value !== 'boolean') {
    throw new Error(`Historian ${name} must be boolean`);
  }
  return value;
}

export function validateProjectDocument(
  raw: unknown,
): ProjectDocument {
  const value = object(raw);
  keys(value, [
    'version',
    'enabled',
    'model',
    'focus',
    'upload',
    'enabledGeneration',
    'revision',
  ]);
  if (value.version !== 1) {
    throw new Error('Invalid Historian project settings version');
  }

  const result: ProjectDocument = {
    version: 1,
    enabledGeneration: token(value.enabledGeneration),
    revision: token(value.revision),
  };
  if (Object.hasOwn(value, 'enabled')) {
    result.enabled = boolean(value.enabled, 'enabled');
  }
  if (Object.hasOwn(value, 'model')) {
    result.model = parseModel(value.model);
  }
  if (Object.hasOwn(value, 'focus')) {
    result.focus = text(value.focus, 'focus', 4000);
  }
  if (Object.hasOwn(value, 'upload')) {
    result.upload = boolean(value.upload, 'upload');
  }
  return result;
}

export function validateProjectChanges(
  raw: unknown,
): readonly ProjectChange[] {
  if (!Array.isArray(raw) || raw.length > CHANGE_KEYS.length) {
    throw new Error('Invalid Historian project changes');
  }

  const seen = new Set<string>();
  return raw.map((item): ProjectChange => {
    const value = object(item);
    const key = CHANGE_KEYS.find(known => known === value.key);
    if (key === undefined) {
      throw new Error('Invalid Historian project field');
    }
    if (seen.has(key)) {
      throw new Error('Duplicate Historian project field');
    }
    seen.add(key);

    if (value.op === 'inherit') {
      keys(value, ['key', 'op']);
      return { key, op: 'inherit' };
    }
    if (value.op !== 'set') {
      throw new Error('Invalid Historian project operation');
    }
    keys(value, ['key', 'op', 'value']);

    if (key === 'enabled' || key === 'upload') {
      return {
        key,
        op: 'set',
        value: boolean(value.value, key),
      };
    }
    if (key === 'model') {
      return {
        key: 'model',
        op: 'set',
        value: parseModel(value.value),
      };
    }
    return {
      key: 'focus',
      op: 'set',
      value: text(value.value, 'focus', 4000),
    };
  });
}

export function projectOverrides(
  document: ProjectDocument | null,
): ProjectOverrides {
  const result: ProjectOverrides = {};
  if (document?.enabled !== undefined) {
    result.enabled = document.enabled;
  }
  if (document?.model !== undefined) {
    result.model = document.model;
  }
  if (document?.focus !== undefined) {
    result.focus = document.focus;
  }
  if (document?.upload !== undefined) {
    result.upload = document.upload;
  }
  return result;
}

export function changedProject(
  snapshot: ProjectSnapshot,
  rawChanges: unknown,
  clock: ProjectClock,
): ProjectSnapshot {
  if (!snapshot.trusted) {
    throw new Error(
      'Historian project settings require a trusted project',
    );
  }

  const changes = validateProjectChanges(rawChanges);
  const before = projectOverrides(snapshot.document);
  const after: ProjectOverrides = { ...before };

  for (const change of changes) {
    if (change.op === 'inherit') {
      delete after[change.key];
    } else if (change.key === 'enabled') {
      after.enabled = change.value;
    } else if (change.key === 'model') {
      after.model = change.value;
    } else if (change.key === 'focus') {
      after.focus = change.value;
    } else {
      after.upload = change.value;
    }
  }

  if (JSON.stringify(before) === JSON.stringify(after)) {
    return snapshot;
  }

  return {
    ...snapshot,
    document: validateProjectDocument({
      version: 1,
      ...after,
      enabledGeneration:
        snapshot.document !== null &&
        before.enabled === after.enabled
          ? snapshot.document.enabledGeneration
          : nextProjectToken(clock),
      revision: nextProjectToken(clock),
    }),
  };
}

export function projectLocation(
  ctx: ConfigurationContext,
  project: string,
): ProjectSnapshot {
  const trusted: unknown = ctx.isProjectTrusted();
  if (typeof trusted !== 'boolean') {
    throw new Error('Historian project trust is unknown');
  }
  return {
    project,
    target: join(
      realpathSync(ctx.cwd),
      CONFIG_DIR_NAME,
      'historian.json',
    ),
    trusted,
    document: null,
  };
}

export function checkProjectDirectory(target: string): void {
  try {
    const directory = lstatSync(dirname(target));
    if (
      directory.isSymbolicLink() ||
      !directory.isDirectory()
    ) {
      throw new Error(
        'Historian project configuration directory must be a real directory',
      );
    }
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code === 'ENOENT') {
      return;
    }
    throw error;
  }
}

export function readProjectAt(
  location: ProjectSnapshot,
): ProjectSnapshot {
  if (!location.trusted) return location;
  checkProjectDirectory(location.target);

  let fd: number;
  try {
    fd = openSync(
      location.target,
      constants.O_RDONLY |
        constants.O_NOFOLLOW |
        constants.O_NONBLOCK,
    );
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code === 'ENOENT') {
      return location;
    }
    throw error;
  }

  try {
    if (!fstatSync(fd).isFile()) {
      throw new Error(
        'Historian project settings must be a regular file',
      );
    }
    return {
      ...location,
      document: validateProjectDocument(
        JSON.parse(readFileSync(fd, 'utf8')),
      ),
    };
  } catch (error) {
    throw new Error(
      `Cannot read valid Historian project settings at ${location.target}`,
      { cause: error },
    );
  } finally {
    closeSync(fd);
  }
}

export function readProject(
  ctx: ConfigurationContext,
  project: string,
): ProjectSnapshot {
  return readProjectAt(projectLocation(ctx, project));
}

export function scopedConfiguration(
  sessionId: string,
  session: SessionSettings,
  projectSnapshot: ProjectSnapshot,
  defaults: StoredPreferences,
  files: UnmergedPreferenceSnapshot,
): ScopedConfiguration {
  const legacy = mergedPreferences(defaults, session);

  const localEnabled = session.enabled;
  const localModel = session.model;
  const localFocus = session.focus;

  const project = projectSnapshot.trusted
    ? projectOverrides(projectSnapshot.document)
    : {};

  const enabledSource =
    localEnabled !== null
      ? 'session'
      : project.enabled !== undefined
        ? 'project'
        : 'global';

  const modelSource =
    localModel !== null
      ? 'session'
      : project.model !== undefined
        ? 'project'
        : 'global';

  const modelOrigin: ConfigurationSource =
    modelSource !== 'global'
      ? modelSource
      : files.local?.model != null
        ? 'global'
        : files.managed?.model != null
          ? 'managed'
          : 'default';

  const focusSource: ConfigurationSource =
    localFocus !== null
      ? 'session'
      : project.focus !== undefined
        ? 'project'
        : files.local?.focus !== undefined
          ? 'global'
          : 'default';

  const enabled =
    localEnabled ?? project.enabled ?? defaults.enabled;
  const model =
    localModel ?? project.model ?? defaults.model;
  const focus =
    localFocus ?? project.focus ?? defaults.focus;

  const enabledGeneration =
    enabledSource === 'global'
      ? defaults.enabledGeneration
      : null;

  const scopedUpload: ScopedUpload | null =
    session.upload !== null
      ? { enabled: session.upload, source: 'session' }
      : project.upload !== undefined
        ? { enabled: project.upload, source: 'project' }
        : null;

  const revisions = session.revisions;

  // What capture depends on. Of the project file that is its identity, its trust and, where the project decides
  // enablement, the token of that enablement. The upload switch is no part of it: neither its value in any scope,
  // nor the revision token that every write of the project file renews, nor the position of its session record.
  const projectEnabledGeneration =
    enabledSource === 'project' && projectSnapshot.document !== null
      ? projectSnapshot.document.enabledGeneration
      : null;

  const boundaryKey = JSON.stringify([
    sessionId,
    enabled,
    enabledSource,
    enabledGeneration,
    legacy.enabledRevision,
    model,
    modelOrigin,
    focus,
    focusSource,
    [projectSnapshot.project, projectSnapshot.target, projectSnapshot.trusted],
    projectEnabledGeneration,
    revisions,
  ]);

  return {
    ...legacy,
    enabled,
    model,
    focus,
    enabledSource,
    modelSource,
    enabledGeneration,
    modelOrigin,
    focusSource,
    scopedUpload,
    projectSnapshot,
    boundaryKey,
  };
}

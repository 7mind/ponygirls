/** What is indexed: the conversation of every session always; the activity of the main sessions, of every
 *  session, or of none. */
export const SETTINGS = ['conversation-and-main-activity', 'everything', 'conversation-only'] as const;
export type Setting = typeof SETTINGS[number];
export const DEFAULT_SETTING: Setting = 'conversation-and-main-activity';

/** Whether a session file is one of the main tree or a subagent's. */
export type Origin = 'main' | 'subagent';

export function isSetting(value: unknown): value is Setting {
  return (SETTINGS as readonly unknown[]).includes(value);
}

export function activityWanted(setting: Setting, origin: Origin): boolean {
  return setting === 'everything' || (setting === 'conversation-and-main-activity' && origin === 'main');
}

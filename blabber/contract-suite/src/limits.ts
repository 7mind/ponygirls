/** The limits a service is configured with (`blabber/docs/config.example.json`, design section 7.6); a world of the contract suite declares those of its service. */

export interface ServiceLimits {
  bodyBytes: number;
  recipients: number;
  participantsPerRoom: number;
  postsPerMinute: number;
  duplicateWindowMs: number;
  pullMaxWaitMs: number;
  pullMaxLimit: number;
  historyMaxLimit: number;
  presenceWindowMs: number;
  /** The retention of a new room. */
  retentionDays: number;
  /** How often retention and the absence sweep run. */
  sweepIntervalMs: number;
}

/** The production values of `blabber/docs/config.example.json`. */
export const PRODUCTION_LIMITS: ServiceLimits = Object.freeze({
  bodyBytes: 8_192,
  recipients: 16,
  participantsPerRoom: 64,
  postsPerMinute: 20,
  duplicateWindowMs: 60_000,
  pullMaxWaitMs: 25_000,
  pullMaxLimit: 50,
  historyMaxLimit: 100,
  presenceWindowMs: 60_000,
  retentionDays: 30,
  sweepIntervalMs: 3_600_000,
});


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
  /** The fixed rules of a participant's about and of a topic: at most this many characters (code points). */
  aboutChars: number;
  topicChars: number;
  presenceWindowMs: number;
  /** The retention of a new room. */
  retentionDays: number;
  /** How often retention and the absence sweep run. */
  sweepIntervalMs: number;
  /** The live socket's timing and limits (the configuration's `live` block, and `LiveTiming` of the server). */
  live: LiveLimits;
}

/** The live socket's heartbeat and the bounds of its sockets that a client can observe. */
export interface LiveLimits {
  /** The server's heartbeat: every this many milliseconds it checks the session and sends a control ping; a socket that
   * has not answered the previous ping by then is closed with 1001. */
  heartbeatMs: number;
  /** Sockets open at once for one account, and of them for one browser session; one more is closed with 1013. */
  socketsPerAccount: number;
  socketsPerSession: number;
  /** The largest binary frame the server reads from a browser. */
  frameBytes: number;
  /** Per socket, the control frames (pongs, the heartbeat's pings) rendered and not yet written, and their payload bytes;
   * one more closes the socket with 1013. */
  queuedFrames: number;
  queuedBytes: number;
}

/** The production values of `blabber/docs/config.example.json`; the heartbeat is the server's `LiveTiming.Production`. */
export const PRODUCTION_LIMITS: ServiceLimits = Object.freeze({
  bodyBytes: 8_192,
  recipients: 16,
  participantsPerRoom: 64,
  postsPerMinute: 20,
  duplicateWindowMs: 60_000,
  pullMaxWaitMs: 25_000,
  pullMaxLimit: 50,
  historyMaxLimit: 100,
  aboutChars: 200,
  topicChars: 200,
  presenceWindowMs: 60_000,
  retentionDays: 30,
  sweepIntervalMs: 3_600_000,
  live: Object.freeze({ heartbeatMs: 30_000, socketsPerAccount: 32, socketsPerSession: 8, frameBytes: 1_024, queuedFrames: 64, queuedBytes: 65_536 }),
});


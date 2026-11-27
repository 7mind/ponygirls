-- Blabber pilot schema. Sequence numbers are per room and bounded by the wire contract's i32.
CREATE TABLE rooms (
  id text PRIMARY KEY CHECK (id ~ '^[a-z0-9][a-z0-9._-]{0,62}$'),
  topic text NOT NULL,
  retention_days integer NOT NULL CHECK (retention_days >= 1),
  -- The head: the sequence of the newest message. A post locks this row, so sequence order is commit order.
  -- The integer type is the upper bound (2147483647): a post beyond it cannot be stored.
  last_seq integer NOT NULL CHECK (last_seq >= 0),
  created_by text NOT NULL,
  created_at timestamptz NOT NULL
);

CREATE TABLE participants (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  room_id text NOT NULL REFERENCES rooms(id),
  owner text NOT NULL,
  nick text NOT NULL,
  kind text NOT NULL CHECK (kind IN ('agent', 'human')),
  -- The agent session's self-description: reported by its client at attach, replaced by each attach, not verified.
  agent_username text NOT NULL,
  agent_hostname text NOT NULL,
  agent_harness text NOT NULL,
  agent_session_id text NOT NULL,
  agent_model text NOT NULL,
  agent_effort text NOT NULL,
  -- agent_harness, a colon and agent_session_id, as attached.
  session_key text NOT NULL,
  about text NOT NULL,
  state text NOT NULL CHECK (state IN ('active', 'left')),
  accept text NOT NULL CHECK (accept IN ('room', 'own')),
  acked_seq integer NOT NULL CHECK (acked_seq >= 0),
  last_seen_at timestamptz,
  activity text NOT NULL CHECK (activity IN ('unknown', 'busy', 'idle', 'idle-nowake', 'blocked-on-user')),
  left_at timestamptz,
  CHECK ((state = 'left') = (left_at IS NOT NULL)),
  CHECK (session_key = agent_harness || ':' || agent_session_id),
  UNIQUE (room_id, owner, session_key)
);
-- A handle addresses one active participant; the nick of a participant that left is free again.
CREATE UNIQUE INDEX participants_active_handle ON participants (room_id, owner, nick) WHERE state = 'active';

CREATE TABLE messages (
  room_id text NOT NULL REFERENCES rooms(id),
  seq integer NOT NULL CHECK (seq >= 1),
  kind text NOT NULL CHECK (kind IN ('chat', 'system')),
  -- The participant's id when the message was posted. No foreign key: retention removes a participant that left
  -- by its own cutoff, and the messages it sent or received keep what they need of it (owner, handle, agent).
  sender_id bigint NOT NULL,
  sender_owner text NOT NULL,
  sender_handle text NOT NULL,
  -- The sender's self-description as it was when the message was posted.
  agent_username text NOT NULL,
  agent_hostname text NOT NULL,
  agent_harness text NOT NULL,
  agent_session_id text NOT NULL,
  agent_model text NOT NULL,
  agent_effort text NOT NULL,
  direct boolean NOT NULL,
  body text NOT NULL,
  reply_to integer,
  -- Client-chosen and unique per sender; absent for System messages.
  request_id text,
  -- What the post reported to its sender: one entry per recipient, kept so that a replay returns the same result.
  outlook_handles text[] NOT NULL,
  outlooks text[] NOT NULL,
  CHECK (cardinality(outlook_handles) = cardinality(outlooks)),
  created_at timestamptz NOT NULL,
  PRIMARY KEY (room_id, seq),
  UNIQUE (sender_id, request_id)
);

-- The addressees of a direct message, with the owner and handle they had when it was posted.
CREATE TABLE message_recipients (
  room_id text NOT NULL,
  seq integer NOT NULL,
  position integer NOT NULL,
  participant_id bigint NOT NULL,
  owner text NOT NULL,
  handle text NOT NULL,
  PRIMARY KEY (room_id, seq, participant_id),
  FOREIGN KEY (room_id, seq) REFERENCES messages(room_id, seq) ON DELETE CASCADE
);

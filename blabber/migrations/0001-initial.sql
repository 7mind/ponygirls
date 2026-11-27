-- Blabber schema (contract 0.2.0). Sequence numbers are per room and bounded by the wire contract's i32.
-- Installable by a role that owns the database without superuser rights: no extension, nothing outside the schema.
CREATE TABLE rooms (
  id text PRIMARY KEY CHECK (id ~ '^[a-z0-9][a-z0-9._-]{0,62}$'),
  topic text NOT NULL,
  retention_days integer NOT NULL CHECK (retention_days >= 1),
  -- The head: the sequence of the newest message. A post locks this row, so sequence order is commit order.
  -- The integer type is the upper bound (2147483647): a post beyond it cannot be stored.
  last_seq integer NOT NULL CHECK (last_seq >= 0),
  created_by text NOT NULL,
  created_at timestamptz NOT NULL,
  -- Present while an administrator has the room archived: when, and the administrator's account.
  archived_at timestamptz,
  archived_by text,
  CHECK ((archived_at IS NULL) = (archived_by IS NULL))
);

CREATE TABLE participants (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  room_id text NOT NULL REFERENCES rooms(id),
  owner text NOT NULL,
  nick text NOT NULL,
  -- agent: an agent session, created by attach with a bearer token. human: the person of an account, created by join
  -- from a browser session; one per room and owner, with the nick 'human'.
  kind text NOT NULL CHECK (kind IN ('agent', 'human')),
  -- The account's display name as it was at the person's last join; empty for an agent session.
  display_name text NOT NULL,
  -- The agent session's self-description: reported by its client at attach, replaced by each attach, not verified.
  -- Absent for a person.
  agent_username text,
  agent_hostname text,
  agent_harness text,
  agent_session_id text,
  agent_model text,
  agent_effort text,
  -- agent_harness, a colon and agent_session_id, as attached; absent for a person.
  session_key text,
  about text NOT NULL,
  state text NOT NULL CHECK (state IN ('active', 'left')),
  accept text NOT NULL CHECK (accept IN ('room', 'own')),
  -- An agent session's acknowledged sequence; a person's read mark.
  acked_seq integer NOT NULL CHECK (acked_seq >= 0),
  -- When the participant was last seen: an agent session's attach and pulls; for a person only the live socket's report
  -- that a visible tab shows the room. Absent for a person never seen.
  last_seen_at timestamptz,
  -- When the participant last became active (attach, join, or again after leaving): with last_seen_at the measure of
  -- the absence sweep.
  active_since timestamptz NOT NULL,
  -- What the agent's client reported with its last pull (ruling R24); 'unknown' before the first and for a person.
  activity text NOT NULL CHECK (activity IN ('unknown', 'busy', 'idle', 'idle-nowake', 'idle-budget-spent', 'idle-held', 'blocked-on-user')),
  left_at timestamptz,
  -- A person's latest report of a live tab that shows the room, while one reports (ruling R31): cleared when the last
  -- report ends, which leaves last_seen_at. Always absent for an agent session.
  reported_at timestamptz,
  CHECK ((state = 'left') = (left_at IS NOT NULL)),
  CHECK (kind = 'human' OR reported_at IS NULL),
  CHECK (kind <> 'agent' OR (
    agent_username IS NOT NULL AND agent_hostname IS NOT NULL AND agent_harness IS NOT NULL AND agent_session_id IS NOT NULL
    AND agent_model IS NOT NULL AND agent_effort IS NOT NULL
    AND session_key IS NOT NULL AND session_key = agent_harness || ':' || agent_session_id
    AND display_name = '' AND nick <> 'human')),
  CHECK (kind <> 'human' OR (
    agent_username IS NULL AND agent_hostname IS NULL AND agent_harness IS NULL AND agent_session_id IS NULL
    AND agent_model IS NULL AND agent_effort IS NULL
    AND session_key IS NULL AND nick = 'human' AND accept = 'room' AND activity = 'unknown')),
  UNIQUE (room_id, owner, session_key)
);
-- A handle addresses one active participant; the nick of a participant that left is free again.
CREATE UNIQUE INDEX participants_active_handle ON participants (room_id, owner, nick) WHERE state = 'active';
-- One person per account and room, active or left.
CREATE UNIQUE INDEX participants_person ON participants (room_id, owner) WHERE kind = 'human';

CREATE TABLE messages (
  room_id text NOT NULL REFERENCES rooms(id),
  seq integer NOT NULL CHECK (seq >= 1),
  kind text NOT NULL CHECK (kind IN ('chat', 'system')),
  -- What a System message records; absent for a Chat message.
  event text CHECK (event IN ('topic', 'archived', 'unarchived')),
  -- The account that posted the message or caused the event (the wire's actor).
  sender_owner text NOT NULL,
  -- The participant that posted the message or caused the event, with its handle and kind then; absent exactly for a
  -- System message that no participant of the room caused. No foreign key: retention removes a participant that left
  -- by its own cutoff, and the messages it sent or received keep what they need of it (owner, handle, agent).
  sender_id bigint,
  sender_handle text,
  sender_kind text CHECK (sender_kind IN ('agent', 'human')),
  -- The sender's self-description as it was when the message was posted; present exactly for an agent sender.
  agent_username text,
  agent_hostname text,
  agent_harness text,
  agent_session_id text,
  agent_model text,
  agent_effort text,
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
  CHECK ((sender_id IS NULL) = (sender_handle IS NULL) AND (sender_id IS NULL) = (sender_kind IS NULL)),
  CHECK ((agent_username IS NOT NULL) = (sender_kind IS NOT DISTINCT FROM 'agent')
    AND (agent_username IS NULL) = (agent_hostname IS NULL) AND (agent_username IS NULL) = (agent_harness IS NULL)
    AND (agent_username IS NULL) = (agent_session_id IS NULL) AND (agent_username IS NULL) = (agent_model IS NULL)
    AND (agent_username IS NULL) = (agent_effort IS NULL)),
  CHECK (kind <> 'chat' OR (event IS NULL AND sender_id IS NOT NULL)),
  CHECK (kind <> 'system' OR (event IS NOT NULL AND NOT direct AND reply_to IS NULL AND request_id IS NULL
    AND (event = 'topic') = (sender_id IS NOT NULL) AND (event = 'topic' OR body = ''))),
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

-- Every declared account id the instance has installed, and when it disappeared from the configuration: an id names
-- one principal for the life of the instance (design section 4.3). Written by the account layer.
CREATE TABLE declared_ids (
  id text PRIMARY KEY,
  first_installed_at timestamptz NOT NULL,
  removed_at timestamptz
);

-- Install only in a dedicated database, under the Pi operator's own role.
CREATE SCHEMA pi_inbox;
REVOKE ALL ON SCHEMA pi_inbox FROM PUBLIC;
CREATE TABLE pi_inbox.metadata (
  singleton boolean PRIMARY KEY CHECK (singleton), version integer NOT NULL,
  identity uuid NOT NULL, generation bigint NOT NULL CHECK (generation >= 0)
);
INSERT INTO pi_inbox.metadata VALUES (true, 1, gen_random_uuid(), 0);

-- A project path or session identifier can exceed PostgreSQL's btree tuple
-- limit. Index fixed-width digests, but always read and compare the full text.
CREATE FUNCTION pi_inbox.digest(value text) RETURNS bytea
  LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE AS $$ SELECT pg_catalog.sha256(pg_catalog.convert_to(value, 'UTF8')) $$;
CREATE TABLE pi_inbox.projects (
  project text COLLATE "C" NOT NULL,
  project_key bytea GENERATED ALWAYS AS (pi_inbox.digest(project)) STORED PRIMARY KEY,
  next_number bigint NOT NULL CHECK (next_number > 0),
  next_action_number bigint NOT NULL DEFAULT 1 CHECK (next_action_number > 0),
  next_answer_number bigint NOT NULL DEFAULT 1 CHECK (next_answer_number > 0)
);
CREATE TABLE pi_inbox.decisions (
  project text COLLATE "C" NOT NULL,
  project_key bytea GENERATED ALWAYS AS (pi_inbox.digest(project)) STORED REFERENCES pi_inbox.projects,
  number bigint NOT NULL CHECK (number > 0),
  session_id text COLLATE "C" NOT NULL, tool_call_id text COLLATE "C" NOT NULL,
  revision bigint NOT NULL CHECK (revision > 0), created_at text NOT NULL, updated_at text NOT NULL,
  context text NOT NULL, activity text NOT NULL DEFAULT '[]',
  question text NOT NULL, options text NOT NULL, recommended text NOT NULL, recommendation text NOT NULL,
  status text NOT NULL CHECK (status IN ('pending', 'answered', 'dismissed')),
  answer text, CHECK ((status = 'answered') = (answer IS NOT NULL)),
  PRIMARY KEY (project_key, number)
);
CREATE TABLE pi_inbox.operator_actions (
  project text COLLATE "C" NOT NULL,
  project_key bytea GENERATED ALWAYS AS (pi_inbox.digest(project)) STORED REFERENCES pi_inbox.projects,
  number bigint NOT NULL CHECK (number > 0),
  session_id text COLLATE "C" NOT NULL, tool_call_id text COLLATE "C" NOT NULL,
  revision bigint NOT NULL CHECK (revision > 0), created_at text NOT NULL, updated_at text NOT NULL,
  context text NOT NULL, activity text NOT NULL DEFAULT '[]',
  request text NOT NULL, instructions text NOT NULL, marker text, marker_revision bigint,
  status text NOT NULL CHECK (status IN ('pending', 'done', 'dismissed')),
  note text, CHECK (note IS NULL OR status <> 'pending'),
  PRIMARY KEY (project_key, number)
);
CREATE TABLE pi_inbox.answers (
  project text COLLATE "C" NOT NULL,
  project_key bytea GENERATED ALWAYS AS (pi_inbox.digest(project)) STORED REFERENCES pi_inbox.projects,
  number bigint NOT NULL CHECK (number > 0),
  session_id text COLLATE "C" NOT NULL, tool_call_id text COLLATE "C" NOT NULL,
  revision bigint NOT NULL CHECK (revision > 0), created_at text NOT NULL, updated_at text NOT NULL,
  context text NOT NULL, activity text NOT NULL DEFAULT '[]',
  question text NOT NULL, answer text, entry_id text,
  status text NOT NULL CHECK (status IN ('asked', 'unread', 'viewed')),
  CHECK (status = 'viewed' OR ((status = 'asked') = (answer IS NULL))),
  PRIMARY KEY (project_key, number)
);
CREATE UNIQUE INDEX ON pi_inbox.decisions (project_key, pi_inbox.digest(session_id), pi_inbox.digest(tool_call_id));
CREATE UNIQUE INDEX ON pi_inbox.operator_actions (project_key, pi_inbox.digest(session_id), pi_inbox.digest(tool_call_id));
CREATE UNIQUE INDEX ON pi_inbox.answers (project_key, pi_inbox.digest(session_id), pi_inbox.digest(tool_call_id));
CREATE INDEX ON pi_inbox.projects USING hash (project);
CREATE INDEX ON pi_inbox.decisions USING hash (project);
CREATE INDEX ON pi_inbox.operator_actions USING hash (project);
CREATE INDEX ON pi_inbox.answers USING hash (project);

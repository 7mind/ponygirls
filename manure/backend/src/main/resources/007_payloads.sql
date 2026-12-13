-- No metadata FK: these commits deliberately precede receipts and can outlive deletion.
CREATE TABLE manure.payload_versions (
    version bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    artifact text COLLATE "C" NOT NULL CHECK (artifact ~ '^[0-9a-f]{32}$'),
    state integer NOT NULL CHECK (state IN (0,1,2)), -- staged, live, retired
    entries integer NOT NULL DEFAULT 0 CHECK (entries >= 0)
);
CREATE UNIQUE INDEX payload_current_version ON manure.payload_versions (artifact,state) WHERE state < 2;
CREATE INDEX payload_artifact_versions ON manure.payload_versions (artifact,version);

CREATE TABLE manure.payload_entries (
    entry bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    version bigint NOT NULL REFERENCES manure.payload_versions,
    path_key bytea NOT NULL CHECK (octet_length(path_key) = 32),
    path bytea NOT NULL CHECK (octet_length(path) BETWEEN 1 AND 4096),
    directory boolean NOT NULL,
    size bigint CHECK (size IS NULL OR (size >= 0 AND NOT directory)), -- NULL: directory or unwritten file
    UNIQUE (version,path_key)
);
CREATE INDEX payload_version_entries ON manure.payload_entries (version,entry);

CREATE TABLE manure.payload_pieces (
    entry bigint NOT NULL REFERENCES manure.payload_entries,
    piece bigint NOT NULL CHECK (piece >= 0),
    bytes bytea NOT NULL CHECK (octet_length(bytes) BETWEEN 1 AND 65536),
    PRIMARY KEY (entry,piece)
);
ALTER TABLE manure.payload_pieces ALTER COLUMN bytes SET STORAGE EXTERNAL;

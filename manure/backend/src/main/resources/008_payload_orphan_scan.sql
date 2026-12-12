CREATE TABLE manure.payload_orphan_scan (
    singleton boolean PRIMARY KEY CHECK (singleton),
    after_version bigint NOT NULL CHECK (after_version >= 0),
    through_version bigint NOT NULL CHECK (through_version >= after_version)
);

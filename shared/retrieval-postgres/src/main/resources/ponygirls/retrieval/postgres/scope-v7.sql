-- Keep the existing first pair per key, including every pre-v7 pair. A read of the
-- parent sees extra pairs too, so no existing equality statement has to change.
CREATE TABLE pony_retrieval_extra_attributes(ordinal integer NOT NULL CHECK(ordinal>0),
  PRIMARY KEY(namespace,source_id,key,ordinal),
  FOREIGN KEY(namespace,source_id) REFERENCES pony_retrieval_sources(namespace,id))
  INHERITS (pony_retrieval_attributes);
CREATE INDEX pony_retrieval_attributes_key ON pony_retrieval_attributes(namespace,key);
CREATE INDEX pony_retrieval_extra_attributes_key ON pony_retrieval_extra_attributes(namespace,key);

CREATE TABLE pony_retrieval_source_admission(namespace text NOT NULL, source_id text NOT NULL, account bytea NOT NULL,
  PRIMARY KEY(namespace,source_id),
  FOREIGN KEY(namespace,source_id) REFERENCES pony_retrieval_sources(namespace,id) ON DELETE CASCADE);
CREATE INDEX pony_retrieval_source_admission_owner ON pony_retrieval_source_admission(namespace,sha256(account));
CREATE INDEX pony_retrieval_chunks_generation ON pony_retrieval_chunks(namespace,generation);

-- Hash exclusion compares the full framed key on collisions, without a btree size bound on the raw keys.
CREATE TABLE pony_retrieval_enabled_accounts(namespace text NOT NULL, account bytea NOT NULL,
  EXCLUDE USING hash ((namespace || ':' || encode(account,'hex')) COLLATE "C" WITH =));
CREATE INDEX pony_retrieval_enabled_account ON pony_retrieval_enabled_accounts(namespace,sha256(account));
CREATE TABLE pony_retrieval_memberships(namespace text NOT NULL, account bytea NOT NULL, group_key bytea NOT NULL,
  EXCLUDE USING hash ((namespace || ':' || encode(account,'hex') || ':' || encode(group_key,'hex')) COLLATE "C" WITH =));
CREATE INDEX pony_retrieval_memberships_account ON pony_retrieval_memberships(namespace,sha256(account));
CREATE INDEX pony_retrieval_memberships_group ON pony_retrieval_memberships(namespace,sha256(group_key));

-- Dependency order: a zero right reference loads the atom named by left; a signed reference
-- to an earlier instruction denotes its value or its negation.
CREATE OR REPLACE FUNCTION pony_retrieval_scope_holds(atoms boolean[], lhs int[], rhs int[], is_and int[], roots int[])
RETURNS boolean LANGUAGE plpgsql IMMUTABLE STRICT PARALLEL SAFE AS $$
DECLARE regs boolean[] := '{}'; i int; l int; r int; a boolean; b boolean;
BEGIN
  FOR i IN 1..cardinality(lhs) LOOP
    l:=lhs[i]; r:=rhs[i];
    IF r=0 THEN
      regs[i]:=atoms[l];
    ELSE
      a:=regs[abs(l)] <> (l<0); b:=regs[abs(r)] <> (r<0);
      regs[i]:=CASE WHEN is_and[i]=1 THEN a AND b ELSE a OR b END;
    END IF;
  END LOOP;
  FOREACH i IN ARRAY roots LOOP
    IF regs[abs(i)] = (i<0) THEN RETURN false; END IF;
  END LOOP;
  RETURN true;
END $$;

-- PostgreSQL 18's builtin pg_unicode_fast uses Unicode 16 full case mapping. NUL is not a
-- PostgreSQL text character, and interrupts final-sigma context; fold each NUL-free run.
CREATE OR REPLACE FUNCTION pony_retrieval_attribute_fold(raw bytea)
RETURNS bytea LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE AS $$
  SELECT CASE WHEN position('\x00'::bytea IN raw)=0
    THEN convert_to(lower(convert_from(raw,'UTF8') COLLATE pg_catalog.pg_unicode_fast),'UTF8')
    ELSE (SELECT string_agg(convert_to(lower(convert_from(decode(part[1],'escape'),'UTF8') COLLATE pg_catalog.pg_unicode_fast),'UTF8') ||
      CASE WHEN part[2]='\000' THEN '\x00'::bytea ELSE ''::bytea END,''::bytea ORDER BY ordinal)
      FROM regexp_matches(encode(raw,'escape'),$pattern$((?:[^\\]+|\\\\|\\(?!000)[0-7]{3})*)(\\000|$)$pattern$,'g')
        WITH ORDINALITY AS pieces(part,ordinal))
  END
$$;

-- Raw UTF-8 bytes plus the additional bytes of JSON escaping, on the selected rows only.
CREATE OR REPLACE FUNCTION pony_retrieval_attribute_json_bytes(raw bytea)
RETURNS bigint LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE AS $$
  -- 'escape' doubles backslashes and makes NUL/high bytes three-digit octal escapes.
  -- Remove those slash pairs before looking for NUL escapes, so a literal \000 is not counted.
  SELECT octet_length(raw)::bigint + regexp_count(e,$pattern$\\\\$pattern$)::bigint
    + 5 * regexp_count(regexp_replace(e,$pattern$\\\\$pattern$,'','g'),$pattern$\\000$pattern$)::bigint
    + regexp_count(e,$pattern$["\x08\x09\x0a\x0c\x0d]$pattern$)::bigint
    + 5 * regexp_count(e,$pattern$[\x01-\x07\x0b\x0e-\x1f]$pattern$)::bigint
  FROM (SELECT encode(raw,'escape') AS e) encoded
$$;

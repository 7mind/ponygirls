CREATE TABLE pony_retrieval_lex_rules(
  namespace text PRIMARY KEY, name text NOT NULL, revision integer NOT NULL, spec_sha256 text NOT NULL,
  ready boolean NOT NULL DEFAULT true, build uuid NOT NULL DEFAULT gen_random_uuid(), UNIQUE(namespace,build));
ALTER TABLE pony_retrieval_head_chunks ALTER COLUMN document DROP NOT NULL;
ALTER TABLE pony_retrieval_chunks ALTER COLUMN document DROP NOT NULL;
ALTER TABLE pony_retrieval_parked_chunks ALTER COLUMN token_text DROP NOT NULL;

-- Do not populate shadow evidence from legacy bodies. NOT VALID admits existing rows, not new writes.
DO $$
DECLARE tab text;
BEGIN
  FOREACH tab IN ARRAY ARRAY['pony_retrieval_head_chunks','pony_retrieval_parked_chunks','pony_retrieval_chunks'] LOOP
    EXECUTE format('ALTER TABLE %I ADD COLUMN lex_build uuid, ADD COLUMN segments bytea,
      ADD COLUMN terms bytea[], ADD COLUMN frequencies bigint[], ADD COLUMN lex_keys bytea[],
      ADD COLUMN plain_starts integer[], ADD COLUMN plain_places bigint[],
      ADD COLUMN parts_starts integer[], ADD COLUMN parts_places bigint[],
      ADD FOREIGN KEY(namespace,lex_build) REFERENCES pony_retrieval_lex_rules(namespace,build),
      ADD CHECK (lex_build IS NOT NULL AND segments IS NOT NULL AND terms IS NOT NULL AND frequencies IS NOT NULL
        AND lex_keys IS NOT NULL AND plain_starts IS NOT NULL AND plain_places IS NOT NULL
        AND parts_starts IS NOT NULL AND parts_places IS NOT NULL
        AND 0<ALL(frequencies) AND cardinality(lex_keys)<=cardinality(terms)
        AND cardinality(terms)=cardinality(frequencies) AND cardinality(plain_starts)=cardinality(terms)+1
        AND cardinality(parts_starts)=cardinality(terms)+1 AND plain_starts[1]=1 AND parts_starts[1]=1
        AND plain_starts[cardinality(plain_starts)]=cardinality(plain_places)+1
        AND parts_starts[cardinality(parts_starts)]=cardinality(parts_places)+1) NOT VALID',tab);
    EXECUTE format('CREATE INDEX ON %I(namespace) WHERE lex_build IS NULL',tab);
  END LOOP;
END $$;
CREATE INDEX pony_retrieval_head_lex_keys ON pony_retrieval_head_chunks USING gin(lex_keys);
CREATE INDEX pony_retrieval_pub_lex_keys ON pony_retrieval_chunks USING gin(lex_keys);

-- Sorted occurrence slices of the terms in ONE stream. Probe from the shortest slice, binary searching the rest.
CREATE FUNCTION pony_retrieval_lex_phrase(starts int[], places bigint[], slots int[], offsets int[])
RETURNS boolean LANGUAGE plpgsql IMMUTABLE STRICT PARALLEL SAFE AS $$
DECLARE n int := cardinality(slots); anchor int := 1; i int; j int; lo int; hi int; mid int; wanted bigint; ok boolean;
BEGIN
  FOR i IN 1..n LOOP
    IF slots[i]=0 THEN RETURN false; END IF;
    IF starts[slots[i]+1]-starts[slots[i]] < starts[slots[anchor]+1]-starts[slots[anchor]] THEN anchor:=i; END IF;
  END LOOP;
  FOR j IN starts[slots[anchor]]..starts[slots[anchor]+1]-1 LOOP
    ok:=true;
    FOR i IN 1..n LOOP
      IF i=anchor THEN CONTINUE; END IF;
      wanted:=places[j]-offsets[anchor]+offsets[i];
      lo:=starts[slots[i]]; hi:=starts[slots[i]+1];
      WHILE lo<hi LOOP
        mid:=lo+(hi-lo)/2;
        IF places[mid]<wanted THEN lo:=mid+1; ELSE hi:=mid; END IF;
      END LOOP;
      IF (wanted >> 32)<>(places[j] >> 32) OR lo=starts[slots[i]+1] OR places[lo]<>wanted THEN ok:=false; EXIT; END IF;
    END LOOP;
    IF ok THEN RETURN true; END IF;
  END LOOP;
  RETURN false;
END $$;

-- Exact byte lookups, position tests, booleans and checked bigint arithmetic. No user text or SQL fragments.
CREATE FUNCTION pony_retrieval_lex_evaluate(terms bytea[], freq bigint[], ps int[], pp bigint[], ss int[], sp bigint[], asked bytea[], code bigint[])
RETURNS bigint LANGUAGE plpgsql IMMUTABLE STRICT PARALLEL SAFE AS $$
DECLARE slots int[] := '{}'; regs bigint[] := '{}'; ts int[]; ds int[]; pc int := 1; nwords int := cardinality(code); a int; lastarg int; i int;
        op int; lo int; hi int; mid int; t bytea; v bigint;
BEGIN
  FOREACH t IN ARRAY asked LOOP
    lo:=1; hi:=cardinality(terms)+1;
    WHILE lo<hi LOOP
      mid:=lo+(hi-lo)/2;
      IF terms[mid]<t THEN lo:=mid+1; ELSE hi:=mid; END IF;
    END LOOP;
    slots:=array_append(slots,CASE WHEN terms[lo]=t THEN lo ELSE 0 END);
  END LOOP;
  WHILE pc<=nwords LOOP
    IF code[pc+1] IS NULL OR code[pc+1] NOT BETWEEN 0 AND nwords-pc-1 THEN RAISE EXCEPTION 'invalid lexical instruction length'; END IF;
    op:=code[pc]; a:=pc+2; lastarg:=a+code[pc+1]-1;
    CASE op
    WHEN 1 THEN v:=code[a];
    WHEN 2 THEN v:=coalesce(freq[slots[code[a]]],0);
    WHEN 3 THEN
      ts:='{}'; ds:='{}'; i:=a;
      WHILE i<=lastarg LOOP ds:=array_append(ds,code[i]::int); ts:=array_append(ts,slots[code[i+1]]); i:=i+2; END LOOP;
      v:=(pony_retrieval_lex_phrase(ps,pp,ts,ds) OR pony_retrieval_lex_phrase(ss,sp,ts,ds))::int;
    WHEN 4 THEN v:=1; FOR i IN a..lastarg LOOP IF regs[code[i]]=0 THEN v:=0; EXIT; END IF; END LOOP;
    WHEN 5 THEN v:=0; FOR i IN a..lastarg LOOP IF regs[code[i]]<>0 THEN v:=1; EXIT; END IF; END LOOP;
    WHEN 6 THEN v:=(regs[code[a]]=0)::int;
    WHEN 7 THEN v:=CASE WHEN regs[code[a]]<>0 THEN regs[code[a+1]] ELSE regs[code[a+2]] END;
    WHEN 8 THEN v:=0; FOR i IN a..lastarg LOOP v:=v+regs[code[i]]; END LOOP;
    WHEN 9 THEN v:=0; FOR i IN a..lastarg LOOP v:=greatest(v,regs[code[i]]); END LOOP;
    WHEN 10 THEN RETURN CASE WHEN regs[code[a]]<>0 THEN regs[code[a+1]] END;
    ELSE RAISE EXCEPTION 'invalid lexical instruction';
    END CASE;
    regs[pc]:=v; pc:=lastarg+1;
  END LOOP;
  RAISE EXCEPTION 'incomplete lexical plan';
END $$;

#!/usr/bin/env python3
"""Read-only probe of Chronicle search's ANN leg: recall@10 and recall@100 of the product's semantic (HNSW) leg against an
exact scan of the same visible rows, for one reader, in one READ ONLY REPEATABLE READ transaction. See
ann-recall-probe.md (what it measures, how to run it before and after a deployment, the comparison rule).

  ann-recall-probe.py measure --reader USER --work-mem MEMORY [--indexing-default on|off] [--queries 200] [--seed 20261122] --out BASELINE.json ...
  ann-recall-probe.py measure --reader USER --work-mem MEMORY [--indexing-default on|off] --queries-from BASELINE.json --out AFTER.json ...
  ann-recall-probe.py compare BASELINE.json AFTER.json

--work-mem is the work_mem of the service's role on the database that is probed. It has no default: the probe sets it
for its own session, where it sizes the scan's memory, so it decides which regime of the leg is measured.

The probe measures one embedding space, the one of the reader's owner target (--space names another), in the stored
form of that space's vectors (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md; StoredVector.scala), which
it reads from the space's row. A result names its form, and a baseline is of one space and so of one form.
  piece  A piece's vector is in the piece's search row (`ch_search_chunks.embedding`), and the vector index is over the
         search rows (`ch_search_hnsw_d<d>`). The schemas `pre-l5` and `l5`: the statements of the releases that the
         probe was written beside, as they were.
  text   One vector for each distinct text of an owner in a table of the space's own, which the space's one vector
         index is over, and a reference from each piece that has a vector (the form of every space that a start has
         registered since migration 044). The schema `text`: the leg is the text of the statement that the service
         sends for the agents' search by meaning without a filter, to the character through the relation that has
         each candidate's distance, with the same parameters bound. It is the service's of one commit, which this
         script names (SERVICE_COMMIT), every result of the schema names (`legOf`) and the screen shows. The exact
         scan reads the space's vector table once, in block ranges.
         --indexing-default is required for this form and has no default: the deployment's default of an owner's
         indexing (the service's configuration, indexing.defaultEnabled) is the one literal of the leg's statement
         that the database does not hold.
The leg of the schema `text` is a copy of the service's statement. chronicle/scripts/test-ann-recall-probe.sh holds the
copy to what a native server sends, and between runs of that check nothing notices that the two have come apart: run
it against the release that is deployed before the probe is used on a deployment.

The connection is libpq's: PGHOST, PGPORT, PGDATABASE, PGUSER and a password file or service (`--dsn` instead); the probe
never reads or prints credentials. It writes nothing to the database and makes no model call: its query vectors are
stored vectors of the reader's visible rows (of the form `text`: of the reader's visible texts, each text once), sampled
with a fixed seed by the baseline run, which saves them in its output file; the after run reuses exactly those
(--queries-from)."""
import argparse, collections, hashlib, json, os, random, re, subprocess, sys, tempfile, time

PROBE_VERSION = 4
GATE_MIN_QUERIES = 200

KS = (10, 100)
CANDIDATES_PER_LEG = 1000  # CandidatePolicy.candidatesPerLeg
# CandidateSql.configureStatements (SearchPolicy.configure) and the first pass's scan budget (SemanticLegBudget.production
# firstScanTuples = CandidatePolicy.maxScanTuples): identical before and after L5.
ANN_SETTINGS = ('hnsw.iterative_scan', 'strict_order'), ('hnsw.ef_search', '1000'), ('hnsw.max_scan_tuples', '200000'), ('hnsw.scan_mem_multiplier', '4')
EXECUTABLE_POLICIES = "'ContextAwareProblemsV1'"  # IndexProfiles.executablePolicies (IndexPolicy.values)
# Database.visible (the same text before and after L5); `{reader}` a quoted literal.
VISIBLE = ("EXISTS(SELECT 1 FROM ch_users ou WHERE ou.id=s.owner AND ou.enabled) AND EXISTS(SELECT 1 FROM ch_users ru WHERE ru.id={reader} AND ru.enabled) "
           "AND (s.owner={reader} OR EXISTS(SELECT 1 FROM ch_members a JOIN ch_members b ON a.group_id=b.group_id WHERE a.user_id={reader} AND b.user_id=s.owner)) "
           "AND NOT s.tombstone")
COMPATIBLE = ("EXISTS(SELECT compatible.embedding_space FROM ch_index_profiles compatible WHERE compatible.profile=ch.profile "
              f"AND compatible.policy IN({EXECUTABLE_POLICIES}) AND compatible.embedding_space={{space}} OFFSET 0)")  # IndexProfiles.compatibleSql
# The search row `ch` is a piece of its session's published generation: before L5 (62714e81 Search.statement
# `authorized`) a row of that generation itself; from L5 on (GenerationRows.publishedInfo) also a retained row of an
# origin inside one of the published lineage version's piece segments.
PUBLISHED_INFO = {
    'pre-l5': "SELECT r0.metadata FROM ch_revision_info r0 WHERE r0.session_id=s.id AND r0.revision=ch.revision AND s.published=ch.generation",
    'l5': ("SELECT own.metadata FROM ch_revision_info own WHERE s.published=ch.generation AND own.session_id=s.id AND own.revision=ch.revision "
           "UNION ALL SELECT held.metadata FROM ch_generations p JOIN ch_revision_info held ON held.session_id=s.id AND held.revision=p.revision "
           "WHERE p.id=s.published AND s.published<>ch.generation AND (s.published=ch.generation OR (SELECT true FROM ch_lineage_segments held_m "
           "WHERE held_m.lineage=p.lineage AND held_m.origin=ch.generation AND held_m.since<=p.lineage_version AND (held_m.until IS NULL OR held_m.until>p.lineage_version) "
           "AND held_m.kind='piece' AND ch.ordinal>=held_m.lo AND ch.ordinal<held_m.hi LIMIT 1))")}
# The product's fields of the leg (Search.statement `fields`).
FIELDS = {'pre-l5': 'ch.id,ch.generation,ch.session_id,ch.revision,ch.embedding',
          'l5': 'ch.id,ch.generation,ch.session_id,ch.revision,ch.ordinal,ch.embedding'}
# The product's order of equal distances (CandidateSql.rerankCtes and LegPass.Exact): before L5 (4dfd4f48) the row id; from
# L5 on SearchPolicy.tieBreak (session_id, ordinal, id; ascending, NULLs last).
TIE_BREAK = {'pre-l5': ('id',), 'l5': ('session_id', 'ordinal', 'id'), 'text': ('session_id', 'ordinal', 'id')}
# The pairs of schema variants a comparison accepts (baseline, after): the same variant, or the L5 deployment between them.
SCHEMA_PAIRS = {('pre-l5', 'pre-l5'), ('l5', 'l5'), ('pre-l5', 'l5'), ('text', 'text')}
# The schema `text` is of an embedding space whose vectors are stored in the form `text` (StoredVector.Text): one vector
# for each distinct text of an owner in a table of the space's own, which the space's one vector index is over, and a
# reference from each piece in a second one. Its leg is the text of the statement that the service of this commit sends
# for the agents' search by meaning without a filter (TextSpace.leg), which a result names (`legOf`).
SERVICE_COMMIT = '74a2d5a333b304f432405321f9b83ac73b443e19'
# The block ranges into which the exact pass over a `text` space's vector table is cut, each a statement of its own.
EXACT_RANGES = 16


def tie_columns(schema, alias):
    return ''.join(f', {alias}{column}' for column in TIE_BREAK[schema])


def ranked(rows, schema):
    """(row id, distance) of rows (id, distance, *tie-break columns as text) in the product's order: distance, then the
    tie-break columns (uuid text orders as PostgreSQL's uuid does; ordinals numerically, NULLs last)."""
    def key(row):
        ties = []
        for column, value in zip(TIE_BREAK[schema], row[2:]):
            ties.append((value == '', int(value) if value and column == 'ordinal' else value))
        return (row[1], *ties)
    return [(row[0], row[1]) for row in sorted(rows, key=key)]


def ann_sql(schema, dims, reader, space, vector):
    """The semantic leg's first pass (LegPass.Index) as Search.statement builds it — `authorized` per row inside the
    ordered index scan (OFFSET 0), the profile compatible with the configured space, ordered by CandidateSql.annDistance,
    LIMIT candidatesPerLeg — and each candidate's original-vector distance (what the product reranks by)."""
    authorized = f"(SELECT true FROM ch_sources s CROSS JOIN LATERAL({PUBLISHED_INFO[schema]}) r WHERE s.id=ch.session_id AND {VISIBLE.format(reader=reader)} OFFSET 0)"
    if schema == 'pre-l5':  # 62714e81: the revision join and the published generation in the subquery itself
        authorized = (f"(SELECT true FROM ch_sources s JOIN ch_revision_info r ON r.session_id=s.id AND r.revision=ch.revision WHERE s.id=ch.session_id "
                      f"AND s.published=ch.generation AND {VISIBLE.format(reader=reader)} OFFSET 0)")
    return (f"WITH ann AS MATERIALIZED(SELECT {FIELDS[schema]} FROM ch_search_chunks ch WHERE vector_dims(ch.embedding)={dims} AND {COMPATIBLE.format(space=space)} "
            f"AND {authorized} ORDER BY l2_normalize(ch.embedding)::halfvec({dims}) <=> l2_normalize('{vector}'::vector)::halfvec({dims}) LIMIT {CANDIDATES_PER_LEG}) "
            f"SELECT 'ann', id, embedding <=> '{vector}'::vector{tie_columns(schema, '')} FROM ann")


def visible_rows(schema, dims, reader, space):
    """The leg's visible set from the source side (L5: Search.visibleChunks; before: the same rows as `authorized`)."""
    return (f"ch_sources s JOIN ch_search_chunks ch ON ch.session_id=s.id CROSS JOIN LATERAL({PUBLISHED_INFO[schema]}) r "
            f"WHERE {VISIBLE.format(reader=reader)} AND {COMPATIBLE.format(space=space)} AND vector_dims(ch.embedding)={dims}")


def literal(text):
    return "'" + text.replace("'", "''") + "'"


def argument(value):
    """`value` as one argument of a psql meta-command: in single quotes, where a quote is doubled and a backslash is
    written twice."""
    return "'" + str(value).replace('\\', '\\\\').replace("'", "''") + "'"


def array(items):
    """`items` as the text of a PostgreSQL array, the value of one parameter: each in double quotes, where a quote and a
    backslash are escaped."""
    return '{' + ','.join('"' + str(item).replace('\\', '\\\\').replace('"', '\\"') + '"' for item in items) + '}'


class Aborted(Exception):
    """A budget was reached: the transaction is rolled back and nothing is reported as a measurement."""


class Session:
    """One psql connection driven statement by statement (one transaction across the probe's statements). Inside the
    transaction (`bounded`) every statement runs with statement_timeout = min(the configured one, the time left of the
    budget); none starts once the budget is gone."""
    def __init__(self, dsn, deadline, statement_seconds):
        self.deadline, self.statement_seconds, self.bounded = deadline, statement_seconds, False
        self.sentinel, self.count = 'probe-end-' + os.urandom(8).hex(), 0
        self.errors = tempfile.TemporaryFile(mode='w+')
        self.process = subprocess.Popen(['psql', '-X', '-q', '-At', '-F', '|', '-v', 'ON_ERROR_STOP=1'] + ([dsn] if dsn else []),
                                        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self.errors, text=True, bufsize=1)

    def run(self, statement, parameters=None):
        """The rows of `statement`. With `parameters`, the statement's text has `$1`, `$2` ... in their places and the
        values are bound to it (psql's \\bind: the extended protocol, as the service's driver sends a statement), so
        that no value is part of the text."""
        left = self.deadline - time.monotonic()
        if left <= 0.5:
            raise Aborted('time budget reached')
        self.count += 1
        marker = f'{self.sentinel}-{self.count}'
        limit = f"SET LOCAL statement_timeout = '{int(min(self.statement_seconds, left) * 1000)}';\n" if self.bounded else ''
        sent = statement.rstrip().rstrip(';') + ';\n' if parameters is None else statement + ' \\bind ' + ' '.join(map(argument, parameters)) + ' \\g\n'
        self.process.stdin.write(limit + sent + '\\echo ' + marker + '\n')
        self.process.stdin.flush()
        rows = []
        for line in self.process.stdout:
            line = line.rstrip('\n')
            if line == marker:
                return rows
            rows.append(line.split('|'))
        self.errors.seek(0)
        error = self.errors.read()[-2000:]
        if any(reason in error for reason in ('statement timeout', 'lock timeout', 'transaction timeout', 'idle-in-transaction timeout')):
            raise Aborted(f'server timeout: {error.strip()}')
        raise RuntimeError(f'psql ended: {error.strip()}')

    def close(self, commit):
        try:
            if self.process.poll() is None:
                self.process.stdin.write(('COMMIT' if commit else 'ROLLBACK') + ';\n\\q\n')
                self.process.stdin.flush()
                self.process.wait(timeout=30)
        except (BrokenPipeError, subprocess.TimeoutExpired, OSError):
            pass
        if self.process.poll() is None:
            self.process.kill()  # the server aborts the read-only transaction with the connection


def credits(candidates, exact, k):
    """(credits, denominator) of recall@k: each distinct row among the candidates' first k (in the product's order:
    original-vector distance, then the schema's tie-break) counts once when it is in the exact first k or its distance equals the exact k-th's
    (a tie at the cutoff); the denominator is k, or the exact list's size when smaller."""
    top = exact[:k]
    if not top:
        return 0, 0
    members, cutoff, seen, count = {i for i, _ in top}, top[-1][1], set(), 0
    for row, distance in candidates[:k]:
        if row in seen:
            continue
        seen.add(row)
        count += row in members or distance == cutoff
    return count, len(top)


def bootstrap(per_query, seed, rounds=2000):
    """Seeded percentile bootstrap over queries of Σ credits / Σ denominators: the 95 % interval."""
    rng, n, values = random.Random(seed), len(per_query), []
    for _ in range(rounds):
        sample = [per_query[rng.randrange(n)] for _ in range(n)]
        values.append(sum(c for c, _ in sample) / sum(d for _, d in sample))
    values.sort()
    return values[int(0.025 * rounds)], values[min(rounds - 1, int(0.975 * rounds))]


def write_private(path, data):
    """`data` as JSON at `path`, private whatever was there: a new file created with mode 600 (mkstemp) beside it, then
    atomically renamed over it."""
    fd, temporary = tempfile.mkstemp(dir=os.path.dirname(os.path.abspath(path)), prefix='.ann-recall-probe-')
    try:
        with os.fdopen(fd, 'w') as out:
            json.dump(data, out, indent=1)
        os.replace(temporary, path)
    except BaseException:
        if os.path.exists(temporary):
            os.unlink(temporary)
        raise


def cohort_credits(candidates, exact, k, cohort):
    """recall@k split by neighbour cohort (a diagnostic, not the rule), slot by slot of the exact first k: a slot is
    credited to its neighbour's cohort when the candidates' first k hold that neighbour, or when a slot at the cutoff
    distance is taken by a candidate tied at the cutoff of the same cohort (matched cohort by cohort); a tie filling a
    cutoff slot of the other cohort counts as `ambiguous`; ties beyond the cutoff slots as `unassigned`. Each cohort's
    credits never exceed its slots."""
    top = exact[:k]
    split = dict(root=[0, 0], lineage=[0, 0], ambiguous=0, unassigned=0)
    if not top:
        return split
    cutoff, found = top[-1][1], {row for row, _ in candidates[:k]}
    members = {row for row, _ in top}
    ties = collections.Counter(cohort[row] for row in {row for row, d in candidates[:k] if row not in members and d == cutoff})
    open_slots = collections.Counter()
    for row, distance in top:
        split[cohort[row]][1] += 1
        if row in found:
            split[cohort[row]][0] += 1
        elif distance == cutoff:
            open_slots[cohort[row]] += 1
    for name in ('root', 'lineage'):
        same = min(open_slots[name], ties[name])
        split[name][0] += same
        open_slots[name] -= same
        ties[name] -= same
    split['ambiguous'] = min(sum(open_slots.values()), sum(ties.values()))
    split['unassigned'] = sum(ties.values()) - split['ambiguous']
    return split


def digest(vectors):
    return hashlib.sha256('\n'.join(vectors).encode()).hexdigest()


def configure(session):
    """The settings of the index scan for the transaction, as the service's searches have them; what the session then
    has of them and of the service role's work_mem, and the limits in force."""
    for name, value in ANN_SETTINGS:
        session.run(f'SET LOCAL {name} = {value}')
    settings = {name: session.run(f"SELECT current_setting({literal(name)})")[0][0] for name, _ in ANN_SETTINGS + (('work_mem', ''),)}
    limits = {name: session.run(f"SELECT current_setting({literal(name)}, true)")[0][0]
              for name in ('statement_timeout', 'lock_timeout', 'idle_in_transaction_session_timeout', 'transaction_timeout')}
    return settings, limits


def scored(legs, exact, cohort, seed):
    """recall@k of the legs against the exact lists, per k with its interval and every query's credit; and the
    diagnostic by neighbour cohort."""
    per_k = {}
    for k in KS:
        per_query = [credits(legs[i], exact[i], k) for i in range(len(legs))]
        total = (sum(c for c, _ in per_query), sum(d for _, d in per_query))
        low, high = bootstrap(per_query, seed + k)
        per_k[k] = dict(credits=total[0], of=total[1], recall=total[0] / total[1], ci95=[low, high], perQuery=per_query)
    diagnostics = dict(cohorts={})
    for k in KS:
        splits = [cohort_credits(legs[i], exact[i], k, cohort) for i in range(len(legs))]
        diagnostics['cohorts'][str(k)] = {**{name: [sum(x[name][j] for x in splits) for j in (0, 1)] for name in ('root', 'lineage')},
                                          **{name: sum(x[name] for x in splits) for name in ('ambiguous', 'unassigned')}}
    return per_k, diagnostics


class TextSpace:
    """The statements of the schema `text`: of an embedding space of `dimensions` dimensions whose vectors are stored in
    the form `text` (StoredVector.Text). Every statement has its values as parameters: `$1`, `$2` and `$3` the reader,
    `$4` the space's id, and after them what the statement says.

    `leg` is the service's own text. The others are the probe's, made of the parts of that text: `owners`
    (PostgresArchive.indexedOwners: whose sessions the index shows the reader; it holds the deployment's default of an
    owner's indexing, `indexing.defaultEnabled`, as a literal), `admitted` (PostgresSearch.admittedIds: the reader's
    sessions that have a published generation, as the relation that a statement begins with) and `piece`
    (PieceRetrieval.nearest's predicate: the search row `ch` is of a profile of the space and is a piece of the
    published generation of an admitted session; IndexProfiles.compatibleSql, PieceRetrieval.admittedPiece,
    GenerationRows.publishedPiece). A vector and a reference carry the owner of their piece's session (migration 044
    keeps ch_sources.owner), so the texts that a visible piece holds are rows of `owners` in the vector table."""
    def __init__(self, space, dimensions, indexing_default):
        self.vectors, self.pieces = f'ch_text_vectors_{space[:32]}', f'ch_text_pieces_{space[:32]}'
        self.index, self.type = f'{self.vectors}_hnsw', f'halfvec({dimensions})'
        keys = "ARRAY[encode(sha256(convert_to((ou.id),'UTF8')),'hex')]"
        # IndexingPreferenceSql.allowsAllSql, with the line breaks and the indentation that its source gives the text.
        indexing = (f"(cardinality(({keys}))>0 AND NOT EXISTS(\n      SELECT 1 FROM unnest(({keys})) AS indexing_owner(owner_key)\n"
                    "      LEFT JOIN ponygirls_indexing_preferences AS indexing_pref ON indexing_pref.service='chronicle' AND indexing_pref.owner_key=indexing_owner.owner_key\n"
                    f"      WHERE indexing_owner.owner_key IS NULL OR NOT COALESCE(indexing_pref.admin_override,indexing_pref.user_choice,{'true' if indexing_default == 'on' else 'false'})))")
        self.owners = ("SELECT ou.id FROM ch_users ou WHERE ou.enabled AND EXISTS(SELECT 1 FROM ch_users ru WHERE ru.id=$1 AND ru.enabled) AND (ou.id=$2 OR "
                       f"EXISTS(SELECT 1 FROM ch_members a JOIN ch_members b ON a.group_id=b.group_id WHERE a.user_id=$3 AND b.user_id=ou.id)) AND {indexing}")
        self.admitted = f"admitted AS MATERIALIZED(SELECT s.id,s.published FROM ch_sources s WHERE s.published IS NOT NULL AND s.owner=ANY(ARRAY({self.owners})) AND NOT s.tombstone)"
        published = ("(SELECT true FROM ch_sources ks WHERE ks.id=ch.session_id AND (ks.published=ch.generation OR (SELECT true FROM ch_generations p WHERE p.id=ks.published "
                     "AND ks.published<>ch.generation AND (ks.published=ch.generation OR (SELECT true FROM ch_lineage_segments held_m WHERE held_m.lineage=p.lineage "
                     "AND held_m.origin=ch.generation AND held_m.since<=p.lineage_version AND (held_m.until IS NULL OR held_m.until>p.lineage_version) AND held_m.kind='piece' "
                     "AND ch.ordinal>=held_m.lo AND ch.ordinal<held_m.hi LIMIT 1)))) OFFSET 0)")
        self.piece = f"{COMPATIBLE.format(space='$4')} AND CASE WHEN ch.session_id IN (SELECT a.id FROM admitted a) THEN {published} END"
        self.ties = ','.join(f'ch.{column}' for column in TIE_BREAK['text'])

    def leg(self):
        """The service's statement of the agents' search by meaning without a filter, as PieceRetrieval.candidates builds
        it of a space of the form `text` in the way through the index, to the character through its relation `ranked`
        (its parameters: the reader three times, the space, the query's vector, and that vector again); and after it
        each candidate's id, its distance as the service ranks it, and its place in its session. `ann` is the leg (the
        entries of the vector index nearest first, each giving the pieces that refer to it and pass `piece`, in the
        order of equal distances; LIMIT counts pieces); `ranked` has each candidate's distance to the query's vector."""
        return (f"WITH {self.admitted},ann AS MATERIALIZED(SELECT ch.id,ch.generation,ch.session_id,ch.revision,ch.ordinal,NULL::tsvector AS document,v.embedding FROM {self.vectors} v "
                f"CROSS JOIN LATERAL(SELECT ch.* FROM {self.pieces} r JOIN ch_search_chunks ch ON ch.id=r.chunk WHERE r.owner=v.owner AND r.text_key=v.text_key AND {self.piece} "
                f"ORDER BY {self.ties} OFFSET 0) ch ORDER BY v.embedding <=> $5::{self.type} LIMIT {CANDIDATES_PER_LEG}),"
                "candidates AS(SELECT u.*,NULL::tsquery AS query FROM (SELECT * FROM ann) u),"
                f"ranked AS(SELECT *,CASE WHEN document @@ query THEN ts_rank_cd(document,query) ELSE 0 END AS lex,embedding <=> $6::{self.type} AS distance FROM candidates)"
                " SELECT id,distance,session_id,ordinal FROM ranked")

    def has_vectors(self):
        """Whether an owner of `owners` has a vector in the space: one probe of the vector table's key."""
        return f"SELECT EXISTS(SELECT 1 FROM {self.vectors} v WHERE v.owner=ANY(ARRAY({self.owners})))"

    def texts(self):
        """The texts of `owners` in the space: the rows that the exact pass reads."""
        return f"SELECT count(*) FROM {self.vectors} v WHERE v.owner=ANY(ARRAY({self.owners}))"

    def visible(self, among=''):
        """The visible pieces, from the sessions' side: of each admitted session its search rows that pass `piece` and
        have a reference in the space (the pieces that a leg can give). `among`: a further condition on a row."""
        return (f"admitted c CROSS JOIN LATERAL(SELECT ch.id,ch.session_id,ch.ordinal FROM ch_search_chunks ch WHERE ch.session_id=c.id AND {self.piece} "
                f"AND EXISTS(SELECT 1 FROM {self.pieces} r WHERE r.chunk=ch.id){among} OFFSET 0) ch")

    def sessions_by_space(self):
        """The admitted sessions by the embedding space of the profile of their published generation ('' where the
        profile is not registered)."""
        return (f"WITH {self.admitted} SELECT coalesce(p.embedding_space,''),count(*) FROM admitted a JOIN ch_generations g ON g.id=a.published "
                "LEFT JOIN ch_index_profiles p ON p.profile=g.profile GROUP BY 1")

    def sample(self, taken, wanted):
        """`wanted` query vectors: the stored vectors of the visible texts (a text of `owners` to which a visible piece
        refers) with the smallest md5 of the seed (`$5`), the owner and the key, each text once; looked for among the
        `taken` texts of `owners` with the smallest such md5, whether visible or not. The keys are read without their
        vectors (the vector table's key can answer), and the vectors of the texts drawn by their keys. Owner
        (hexadecimal), key, vector."""
        return (f"WITH {self.admitted} SELECT encode(convert_to(d.owner,'UTF8'),'hex'),encode(d.text_key,'hex'),stored.embedding::text FROM (SELECT t.owner,t.text_key,t.place FROM "
                f"(SELECT v.owner,v.text_key,md5($5::text || ':' || v.owner || ':' || encode(v.text_key,'hex')) AS place FROM {self.vectors} v WHERE v.owner=ANY(ARRAY({self.owners})) "
                f"ORDER BY place LIMIT {taken}) t WHERE EXISTS(SELECT 1 FROM {self.pieces} r JOIN ch_search_chunks ch ON ch.id=r.chunk WHERE r.owner=t.owner AND r.text_key=t.text_key "
                f"AND {self.piece}) ORDER BY t.place LIMIT {wanted}) d JOIN {self.vectors} stored ON stored.owner=d.owner AND stored.text_key=d.text_key ORDER BY d.place")

    def block_range(self, low, high, most, top):
        """One block range of the exact pass: the blocks from `low` to before `high` (none: to the table's end) of the
        vector table, read once and in their order. `q` is the pass's queries, rows (i, the query's vector, its bound),
        of three arrays that are bound to the statement (`$5`, `$6` and `$7`: no vector is part of its text). `near` is, for
        each text of `owners` in the range and each query, the pair within the query's bound (x is the outer side and
        the lateral subquery is not pulled up, so each text is read once and each distance computed once); `held` each
        such text's visible pieces through the references' index, its first `top` in the order of equal distances (a
        text's pieces have one distance). One row (-1, the pairs of `near`), and a row for each pair and piece:
        (i, the piece, the distance, its session, its ordinal). `most`: the pairs and the rows are cut one past it."""
        upper = '' if high is None else f" AND v.ctid<'({high},0)'::tid"
        return (f"WITH {self.admitted},q(i,v,bound) AS MATERIALIZED(SELECT * FROM unnest($5::int[],$6::{self.type}[],$7::float8[])),"
                f"near AS MATERIALIZED(SELECT y.i,x.owner,x.text_key,y.d FROM (SELECT v.owner,v.text_key,v.embedding AS e FROM {self.vectors} v WHERE v.ctid>='({low},0)'::tid{upper} "
                f"AND v.owner=ANY(ARRAY({self.owners})) OFFSET 0) x CROSS JOIN LATERAL(SELECT z.i,z.d FROM (SELECT q.i,x.e <=> q.v AS d,q.bound FROM q OFFSET 0) z WHERE z.d<=z.bound) y LIMIT {most + 1}),"
                "texts AS MATERIALIZED(SELECT DISTINCT n.owner,n.text_key FROM near n),"
                f"held AS MATERIALIZED(SELECT t.owner,t.text_key,p.id,p.session_id,p.ordinal FROM texts t CROSS JOIN LATERAL(SELECT ch.id,ch.session_id,ch.ordinal FROM {self.pieces} r "
                f"JOIN ch_search_chunks ch ON ch.id=r.chunk WHERE r.owner=t.owner AND r.text_key=t.text_key AND {self.piece} ORDER BY {self.ties} LIMIT {top}) p) "
                "SELECT -1,NULL::uuid,(SELECT count(*) FROM near)::float8,NULL::uuid,NULL::int UNION ALL "
                f"(SELECT n.i,h.id,n.d,h.session_id,h.ordinal FROM near n JOIN held h ON h.owner=n.owner AND h.text_key=n.text_key LIMIT {most + 1})")

    def ranked_sessions(self, top):
        """The exact nearest `top` visible pieces to one vector (`$5`), from the sessions' side: every visible piece's
        distance by the vector that its reference names, computed behind OFFSET 0 and sorted outside it by the database
        (no path through the vector index crosses it). The piece, the distance, its session, its ordinal."""
        return (f"WITH {self.admitted} SELECT e.id,e.d,e.session_id,e.ordinal FROM (SELECT ch.id,ch.session_id,ch.ordinal,v.embedding <=> $5::{self.type} AS d FROM {self.visible()} "
                f"JOIN {self.pieces} r ON r.chunk=ch.id JOIN {self.vectors} v ON v.owner=r.owner AND v.text_key=r.text_key OFFSET 0) e ORDER BY e.d,{self.ties.replace('ch.', 'e.')} LIMIT {top}")


def measure_text(args, session, server, baseline, profile, space, described, started):
    """The measurement of an embedding space of the stored form `text` (schema `text`), in the probe's transaction: the
    result. `described`: the space's dimensions as its row's descriptor has them."""
    if args.indexing_default is None:
        sys.exit("--indexing-default: required for an embedding space of the form text, on or off: the deployment's default of an owner's indexing "
                 "(the service's configuration, indexing.defaultEnabled; on where it states none). It has no default: it decides whose sessions the leg may find")
    if not re.fullmatch('[0-9a-f]{64}', space) or not re.fullmatch('[1-9][0-9]{0,4}', described or ''):
        raise RuntimeError('the row of the embedding space is not a space of the form text\'s: an id of 64 hexadecimal digits and its dimensions')
    dims = int(described)
    if args.dimensions and args.dimensions != dims:
        sys.exit(f'--dimensions {args.dimensions}: the embedding space is of {dims} dimensions')
    client = re.search(r'(\d+)', subprocess.run(['psql', '--version'], capture_output=True, text=True).stdout)
    if not client or int(client[1]) < 16:
        sys.exit('an embedding space of the form text: psql 16 or later is needed (the leg is sent with bound parameters, \\bind)')
    text, top = TextSpace(space, dims, args.indexing_default), max(KS)
    reader = [args.reader] * 3
    bound = reader + [space]
    # A statement of this form has its values as parameters, and PostgreSQL logs the text of a statement that fails or
    # is cancelled: without the values of its parameters, whatever the role's default says (PostgreSQL's own is this 0).
    session.run('SET LOCAL log_parameter_max_length_on_error = 0')
    # Before any scan: the space's vector index, the size of its vector table, and whether the reader's owners have a
    # vector in it at all.
    index = text.index
    valid, estimate, size, block = session.run(f"SELECT (SELECT i.indisvalid FROM pg_index i WHERE i.indexrelid=to_regclass({literal(index)}) AND i.indrelid=to_regclass({literal(text.vectors)})), "
                                               f"(SELECT c.reltuples::bigint FROM pg_class c WHERE c.oid=to_regclass({literal(text.vectors)})), pg_relation_size(to_regclass({literal(text.vectors)})), "
                                               "current_setting('block_size')")[0]
    if valid != 't':
        raise RuntimeError(f'the embedding space has no valid vector index {index}: a leg would not be the product\'s')
    if int(estimate) > args.max_table_rows:
        raise Aborted(f'{text.vectors} holds about {int(estimate):,} rows, above --max-table-rows {args.max_table_rows:,}')
    size, block = int(size), int(block)
    if session.run(text.has_vectors(), reader)[0][0] != 't':
        raise Aborted(f'the owners whose sessions {args.reader} may search have no vector in the embedding space yet (after a change of the model a session is searched '
                      'once it is embedded again): nothing to measure')
    counter = f"SELECT 'scans', pg_stat_get_xact_numscans({literal(index)}::regclass)"
    settings, limits = configure(session)
    visible = int(session.run(f"WITH {text.admitted} SELECT count(*) FROM {text.visible()}", bound)[0][0])
    texts = int(session.run(text.texts(), reader)[0][0])
    sessions = session.run(text.sessions_by_space(), reader)
    admitted = dict(thisSpace=sum(int(n) for of, n in sessions if of == space), otherSpaces=sum(int(n) for of, n in sessions if of != space))
    if admitted['otherSpaces']:
        print(f"ann-recall-probe: {admitted['otherSpaces']:,} of {admitted['thisSpace'] + admitted['otherSpaces']:,} admitted sessions are published under another embedding space: "
              "this leg does not search them", file=sys.stderr, flush=True)
    if baseline is None:
        # Query vectors: the stored vectors of visible texts, each text once, by a fixed seed.
        taken = max(4 * args.queries, 1000)
        while True:
            sampled = session.run(text.sample(taken, args.queries), bound + [args.seed])
            if len(sampled) >= args.queries or taken >= texts:
                break
            taken *= 8
        if len(sampled) < args.queries:
            raise Aborted(f'only {len(sampled)} visible texts for {args.reader}')
        queries = [([bytes.fromhex(owner).decode(), key], vector) for owner, key, vector in sampled]
    else:
        queries = [(q['sourceText'], q['vector']) for q in baseline['queryVectors']]
        if baseline['dimensions'] != dims or any(len(v.strip('[]').split(',')) != dims for _, v in queries):
            raise RuntimeError(f'the baseline\'s query vectors are not of {dims} dimensions')
    # The ANN leg per query; its use of the vector index confirmed by the index's own counter of this transaction.
    leg, legs, scans, clock = text.leg(), [], [], time.monotonic()
    for _, vector in queries:
        try:
            before = int(session.run(counter)[0][1])
            rows = session.run(leg, bound + [vector, vector])
            scans.append(int(session.run(counter)[0][1]) - before)
        except Aborted as reason:
            raise Aborted(f'{reason}; {len(legs)} of the {len(queries)} legs had been run, in {time.monotonic() - clock:.0f} s') from None
        legs.append(ranked([(r[0], float(r[1]), r[2], r[3], r[0]) for r in rows], 'text'))  # the product's rerank order
    unscanned = [i for i, n in enumerate(scans) if n < 1]
    if unscanned:
        raise RuntimeError(f'{len(unscanned)} ANN legs did not scan {index} (queries {unscanned[:5]}): not the product\'s plan')
    bounded = [i for i, found in enumerate(legs) if len(found) >= top]
    short = [i for i in range(len(legs)) if i not in set(bounded)]
    if len(short) > args.max_short:
        raise Aborted(f'{len(short)} legs returned fewer than {top} rows (--max-short {args.max_short})')
    # The exact top 100. For every query whose leg returned at least 100 pieces: one sequential read of the space's
    # vector table, in block ranges, keeping the texts within that leg's 100th distance (an upper bound of the exact
    # 100th: those are visible pieces) and then their visible pieces. The first range times the others: its line
    # comes before they are read, and the pass ends there where they would not fit.
    exact = {i: [] for i in range(len(legs))}
    before = int(session.run(counter)[0][1])
    passed = dict(tableBytes=size, texts=texts, ranges=0, seconds=0.0)
    if bounded:
        # The pass's queries: each one's number, its vector and its bound (its leg's 100th distance), as three arrays
        # that are bound to every block range's statement, as a leg's vector is to the leg.
        batch = [array(bounded), array(queries[i][1] for i in bounded), array(repr(legs[i][top - 1][1]) for i in bounded)]
        blocks = size // block
        count = max(1, min(EXACT_RANGES, blocks))
        edges = [blocks * k // count for k in range(count)]
        pairs, returned, seconds = 0, 0, []
        for number, low in enumerate(edges, 1):
            clock = time.monotonic()
            try:
                rows = session.run(text.block_range(low, edges[number] if number < count else None, args.max_exact_rows, top), bound + batch)
            except Aborted as reason:
                read = f'; the {number - 1} read took {sum(seconds):.1f} s, so about {sum(seconds) / (number - 1) * (count - number + 1):.0f} s more were needed' if seconds else ''
                raise Aborted(f'{reason}; the exact pass was at block range {number} of {count} of the vector table{read}') from None
            seconds.append(time.monotonic() - clock)
            pairs += sum(int(float(r[2])) for r in rows if r[0] == '-1')
            returned += sum(1 for r in rows if r[0] != '-1')
            if max(pairs, returned) > args.max_exact_rows:
                raise Aborted(f'the exact pass returned more than --max-exact-rows {args.max_exact_rows:,} rows')
            for i, row, distance, *ties in rows:
                if i != '-1':
                    exact[int(i)].append((row, float(distance), *ties, row))
            if number == 1 and count > 1:
                rest, budget = seconds[0] * (count - 1), session.deadline - time.monotonic()
                print(f"ann-recall-probe: exact pass: range 1 of {count} of the vector table ({size / 2 ** 20:,.0f} MB, {texts:,} texts of the reader's owners, {len(bounded)} distances a text) "
                      f"took {seconds[0]:.2f} s; about {rest:.1f} s for the other {count - 1}; {budget:.0f} s of the budget left", file=sys.stderr, flush=True)
                # What the projection is held to: the budget left, and where --exact-seconds is given no more than that
                # leaves after the first range. Neither ends a range that goes on for longer than was projected.
                left = budget if args.exact_seconds is None else min(budget, max(0.0, args.exact_seconds - seconds[0]))
                if rest > left:
                    own = f'; --exact-seconds {args.exact_seconds:g} for the whole pass' if args.exact_seconds is not None else ''
                    raise Aborted(f'the other {count - 1} block ranges of the exact pass would take about {rest:.1f} s (range 1 of {count} of the vector table took {seconds[0]:.2f} s), '
                                  f'above the {left:.1f} s left for them ({budget:.0f} s of the budget, --max-seconds{own}). Nothing more of the table is read. '
                                  'Give the pass more time in a quiet hour rather than fewer queries')
        passed.update(ranges=count, seconds=round(sum(seconds), 2), firstRangeSeconds=round(seconds[0], 3), distancesPerText=len(bounded))
    plain_exact = lambda vector: session.run(text.ranked_sessions(top), bound + [vector])
    for i in short:
        exact[i] = [(r[0], float(r[1]), r[2], r[3], r[0]) for r in plain_exact(queries[i][1])]
    exact_scans = int(session.run(counter)[0][1]) - before
    if exact_scans:
        raise RuntimeError(f'the exact pass scanned {index} ({exact_scans})')
    exact = {i: ranked(rows, 'text')[:top] for i, rows in exact.items()}
    incomplete = [i for i in bounded if len(exact[i]) < top]
    if incomplete:
        raise RuntimeError(f'exact lists below {top} rows for bounded queries {incomplete[:5]}')
    # Optional cross-check of the read of the vector table against the ranking from the sessions' side (the database's
    # own order) for the first queries.
    for i in range(min(args.verify_exact, len(queries))):
        if [(r[0], float(r[1])) for r in plain_exact(queries[i][1])] != exact[i]:
            raise RuntimeError(f'the exact pass differs from an exact ranking of the sessions\' pieces for query {i}')
    # Diagnostics (not the rule), as of the other schemas: each neighbour's cohort; the content of a neighbour is the
    # stored vector that its reference names. The pieces' ids are bound, each list as one array.
    needed = sorted({row for rows in exact.values() for row, _ in rows} | {row for found in legs for row, _ in found[:top]})
    cohort = {r[0]: 'lineage' if r[2] and int(r[2]) >= 1 else 'root' for r in session.run(
        "SELECT ch.id, ch.session_id, g.lineage_version FROM ch_search_chunks ch LEFT JOIN ch_generations g ON g.id=ch.generation WHERE ch.id = ANY($1::uuid[])", [array(needed)])}
    content = dict(session.run(f"SELECT r.chunk, md5(v.embedding::text) FROM {text.pieces} r JOIN {text.vectors} v ON v.owner=r.owner AND v.text_key=r.text_key WHERE r.chunk = ANY($1::uuid[])",
                               [array(sorted({row for rows in exact.values() for row, _ in rows}))]))
    still_visible = set()
    if baseline is not None:
        old = array(sorted({n[0] for rows in baseline['exactNeighbours'] for n in rows}))
        still_visible = {r[0] for r in session.run(f"WITH {text.admitted} SELECT ch.id FROM {text.visible(' AND ch.id = ANY($5::uuid[])')}", bound + [old])}
    per_k, diagnostics = scored(legs, exact, cohort, args.seed)
    if baseline is not None:
        diagnostics['turnover'] = turnover(baseline['exactNeighbours'], [[(row, content[row], d) for row, d in exact[i]] for i in range(len(queries))], still_visible)
    query_digest = digest([v for _, v in queries])
    result = dict(probe='ann-recall-probe', probeVersion=PROBE_VERSION, reader=args.reader, schema='text', form='text', legOf=SERVICE_COMMIT, tieBreak=list(TIE_BREAK['text']),
                  server=server[0], pgvector=server[1], snapshotAt=server[2], profile=profile, space=space, dimensions=dims, index=index, indexingDefault=args.indexing_default,
                  annSettings=settings, limits=limits, candidatesPerLeg=CANDIDATES_PER_LEG, ks=list(KS), seed=args.seed, queries=len(queries), trial=args.trial,
                  queryDigest=query_digest, queriesFrom=baseline['queryDigest'] if baseline else None, querySourceTexts=[q[0] for q in queries],
                  visibleRows=visible, admittedSessions=admitted, hnswScansPerLeg=[min(scans), max(scans)], legRows=[min(map(len, legs)), max(map(len, legs))],
                  shortLegs=len(short), exactPassRows=sum(len(v) for v in exact.values()), exactPass=passed, seconds=round(time.monotonic() - started, 1),
                  recall={str(k): v for k, v in per_k.items()}, diagnostics=diagnostics)
    if baseline is None:  # as of the other schemas: the query vectors and the exact neighbours, for the after run; private
        result['queryVectors'] = [dict(sourceText=source, vector=vector) for source, vector in queries]
        result['exactNeighbours'] = [[(row, content[row], d) for row, d in exact[i]] for i in range(len(queries))]
    return result


def report_text(args, result, baseline):
    """A `text` result's file and its summary on the screen: counts, seconds and the reader's id, and nothing else of
    the database."""
    if args.out:
        write_private(args.out, result)
    passed, admitted = result['exactPass'], result['admittedSessions']
    print(f"ann-recall-probe: reader {args.reader}, form text, the leg of the service at {result['legOf']}, schema {result['schema']}, {result['queries']} queries "
          f"({'reused from the baseline' if baseline else f'seed {args.seed}'}; digest {result['queryDigest'][:12]}) over {result['visibleRows']:,} visible pieces, "
          f"snapshot {result['snapshotAt']}, {result['seconds']} s; HNSW scans per leg {result['hnswScansPerLeg']}, short legs {result['shortLegs']}")
    if passed['ranges']:
        print(f"  exact pass: one sequential read of the space's vector table ({passed['tableBytes'] / 2 ** 20:,.0f} MB; {passed['texts']:,} texts of the reader's owners, "
              f"{passed['distancesPerText']} distances a text) in {passed['ranges']} block ranges, {passed['seconds']} s")
    if result['shortLegs']:
        print(f"  {result['shortLegs']} legs returned fewer than {max(KS)} pieces: for each, one exact ranking of the visible pieces from the sessions' side")
    if admitted['otherSpaces']:
        print(f"  {admitted['otherSpaces']:,} of {admitted['thisSpace'] + admitted['otherSpaces']:,} admitted sessions are published under another embedding space: this leg does not search them")
    for k in KS:
        v = result['recall'][str(k)]
        print(f"  recall@{k}: {v['credits']}/{v['of']} = {v['recall']:.4f}  95 % interval [{v['ci95'][0]:.4f}, {v['ci95'][1]:.4f}]")
    print_diagnostics(result)


def measure(args):
    if not re.fullmatch(r'[A-Za-z0-9_.@-]{1,128}', args.reader):
        sys.exit('--reader: an account id ([A-Za-z0-9_.@-])')
    for option in ('max_seconds', 'statement_seconds', 'lock_seconds', 'idle_seconds'):
        if not getattr(args, option) * 1000 >= 1:
            sys.exit(f"--{option.replace('_', '-')} {getattr(args, option):g}: at least 0.001, since a limit is sent to PostgreSQL in whole milliseconds and 0 is no limit there")
    baseline = None
    if args.queries_from:
        baseline = json.load(open(args.queries_from))
        if baseline.get('probeVersion') != PROBE_VERSION or not baseline.get('queryVectors'):
            sys.exit(f'--queries-from: not a baseline of probe version {PROBE_VERSION} with saved query vectors')
        if baseline['reader'] != args.reader:
            sys.exit(f'--queries-from: the baseline is of another reader than {args.reader}')  # a refusal names no account but the reader given
        args.seed = baseline['seed']
    elif args.queries < GATE_MIN_QUERIES and not args.trial:
        sys.exit(f'--queries: at least {GATE_MIN_QUERIES} (smaller only with --trial)')
    started, reader = time.monotonic(), literal(args.reader)
    session = Session(args.dsn, started + args.max_seconds, args.statement_seconds)
    result, committed = None, False
    try:
        # Backstops for the whole transaction: transaction_timeout from PostgreSQL 17 on (--no-transaction-timeout:
        # development, to exercise the per-statement bound alone); below 17 the per-statement bound and the idle timeout.
        if not args.no_transaction_timeout:
            session.run(f"SELECT set_config('transaction_timeout', '{int(args.max_seconds * 1000)}', false) WHERE current_setting('server_version_num')::int >= 170000")
        session.run('BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY')
        session.bounded = True
        session.run(f"SET LOCAL idle_in_transaction_session_timeout = '{int(min(args.idle_seconds, args.max_seconds) * 1000)}'")
        session.run(f"SET LOCAL lock_timeout = '{int(args.lock_seconds * 1000)}'")
        session.run(f"SET LOCAL work_mem = {literal(args.work_mem)}")  # the service role's work_mem bounds the iterative scan's memory
        # A distance is read as text, compared as a number, and a leg's 100th is sent back as the bound of the exact
        # pass: its text must read back as the number that the database has, whatever the role's extra_float_digits
        # (3 does in every version; from PostgreSQL 12 on any value above 0 gives the shortest text that does).
        session.run('SET LOCAL extra_float_digits = 3')
        server = session.run("SELECT current_setting('server_version'), (SELECT extversion FROM pg_extension WHERE extname='vector'), now(), "
                             "to_regclass('ch_lineage_segments') IS NOT NULL, (SELECT reltuples::bigint FROM pg_class WHERE oid='ch_search_chunks'::regclass), "
                             "current_setting('transaction_read_only')")[0]
        schema = args.schema if args.schema != 'auto' else 'l5' if server[3] == 't' else 'pre-l5'
        assert server[5] == 'on', 'the transaction is not read-only'
        if int(server[4]) > args.max_table_rows:
            raise Aborted(f'ch_search_chunks holds about {int(server[4]):,} rows, above --max-table-rows {args.max_table_rows:,}')
        target = session.run(f"SELECT t.profile, p.embedding_space FROM ch_owner_targets t JOIN ch_index_profiles p ON p.profile=t.profile WHERE t.owner={reader}")
        profile = target[0][0] if target else None
        space = args.space or (target[0][1] if target else None)
        if space is None:
            raise RuntimeError(f'no owner target for {args.reader}: give --space')
        space_sql = literal(space)
        # The stored form of the space's vectors, from the space's row (StoredVector.of). A registry of before the forms
        # (migration 044) names none: every space of it is of the form `piece`.
        stored = session.run(f"SELECT to_jsonb(e)->>'vector_form', e.descriptor->>3 FROM ch_embedding_spaces e WHERE e.id={space_sql}")
        form = stored[0][0] if stored and stored[0][0] else 'piece'
        if args.schema != 'auto' and (form == 'text') != (schema == 'text'):
            sys.exit(f"--schema {args.schema}: the embedding space is of the form {form}, whose schema is {'text' if form == 'text' else 'pre-l5 or l5'}")
        if baseline is not None and (baseline.get('form', 'piece'), baseline['space']) != (form, space):
            sys.exit(f"--queries-from: the baseline is of the form {baseline.get('form', 'piece')} (embedding space {baseline['space']}), this run of the form {form} "
                     f"(embedding space {space}): a baseline's query vectors are stored vectors of its own space, and a space has one form")
        if form == 'text':
            result = measure_text(args, session, server, baseline, profile, space, stored[0][1], started)
            committed = True
            session.close(True)
            return report_text(args, result, baseline)
        dims = args.dimensions or int(session.run(f"SELECT DISTINCT vector_dims(ch.embedding) FROM ch_search_chunks ch WHERE {COMPATIBLE.format(space=space_sql)} "
                                                  "AND vector_dims(ch.embedding) IS NOT NULL LIMIT 2")[0][0])
        index = f'ch_search_hnsw_d{dims}'
        counter = f"SELECT 'scans', pg_stat_get_xact_numscans({literal(index)}::regclass)"
        settings, limits = configure(session)
        visible = int(session.run(f"SELECT count(*) FROM {visible_rows(schema, dims, reader, space_sql)}")[0][0])
        if baseline is None:
            # Query vectors: stored vectors of the reader's visible rows, by a fixed seed (md5 of seed and row id).
            sampled = session.run(f"SELECT ch.id FROM {visible_rows(schema, dims, reader, space_sql)} ORDER BY md5({literal(str(args.seed))} || ':' || ch.id::text) LIMIT {args.queries}")
            if len(sampled) < args.queries:
                raise Aborted(f'only {len(sampled)} visible rows for {args.reader}')
            vectors = dict(session.run(f"SELECT id, embedding::text FROM ch_search_chunks WHERE id IN ({','.join(literal(r[0]) for r in sampled)})"))
            queries = [(row[0], vectors[row[0]]) for row in sampled]
        else:
            queries = [(q['sourceRow'], q['vector']) for q in baseline['queryVectors']]
            if baseline['dimensions'] != dims or any(len(v.strip('[]').split(',')) != dims for _, v in queries):
                raise RuntimeError(f'the baseline\'s query vectors are not of {dims} dimensions')
        # The ANN leg per query; its HNSW use confirmed by the index's own counter of this transaction around it.
        legs, scans = [], []
        for _, vector in queries:
            before = int(session.run(counter)[0][1])
            rows = session.run(ann_sql(schema, dims, reader, space_sql, vector))
            scans.append(int(session.run(counter)[0][1]) - before)
            legs.append(ranked([(r[1], float(r[2]), *r[3:]) for r in rows], schema))  # the product's rerank order
        unscanned = [i for i, n in enumerate(scans) if n < 1]
        if unscanned:
            raise RuntimeError(f'{len(unscanned)} ANN legs did not scan {index} (queries {unscanned[:5]}): not the product\'s plan')
        # The exact top 100: one sequential pass over the visible rows for every query whose leg returned at least 100
        # rows, keeping the rows within that leg's 100th original-vector distance (an upper bound of the exact 100th
        # distance: those are visible rows), each row's vector read once; a separate exact scan for a shorter leg.
        top = max(KS)
        bounded = [i for i, leg in enumerate(legs) if len(leg) >= top]
        short = [i for i in range(len(legs)) if i not in set(bounded)]
        if len(short) > args.max_short:
            raise Aborted(f'{len(short)} legs returned fewer than {top} rows (--max-short {args.max_short})')
        exact = {i: [] for i in range(len(legs))}
        before = int(session.run(counter)[0][1])
        if bounded:
            values = ','.join(f"({i},{literal(queries[i][1])}::vector,{legs[i][top - 1][1]!r}::float8)" for i in bounded)
            # x: each visible row once, its vector detoasted once (subvector copies it whole); the lateral subquery (OFFSET 0:
            # not pulled up) keeps x the outer side, so the table is read once and every query's distance computed once per row.
            rows = session.run(f"WITH q(i, v, bound) AS MATERIALIZED (VALUES {values}) SELECT y.i, x.id, y.d{tie_columns(schema, 'x.')} FROM "
                               f"(SELECT ch.id{tie_columns(schema, 'ch.').replace(', ch.id', '')}, subvector(ch.embedding, 1, {dims}) AS e "
                               f"FROM {visible_rows(schema, dims, reader, space_sql)} OFFSET 0) x "
                               f"CROSS JOIN LATERAL (SELECT z.i, z.d FROM (SELECT q.i, x.e <=> q.v AS d, q.bound FROM q OFFSET 0) z WHERE z.d <= z.bound) y "
                               f"LIMIT {args.max_exact_rows + 1}")
            if len(rows) > args.max_exact_rows:
                raise Aborted(f'the exact pass returned more than --max-exact-rows {args.max_exact_rows:,} rows')
            for i, row, distance, *ties in rows:
                exact[int(i)].append((row, float(distance), *ties))
        order = ', '.join(f'ch.{column}' for column in TIE_BREAK[schema])
        plain_exact = lambda vector: session.run(f"SELECT ch.id, ch.embedding <=> {literal(vector)}::vector AS d{tie_columns(schema, 'ch.')} "
                                                 f"FROM {visible_rows(schema, dims, reader, space_sql)} ORDER BY d, {order} LIMIT {top}")
        for i in short:
            exact[i] = [(r[0], float(r[1]), *r[2:]) for r in plain_exact(queries[i][1])]
        exact_scans = int(session.run(counter)[0][1]) - before
        if exact_scans:
            raise RuntimeError(f'the exact pass scanned {index} ({exact_scans})')
        exact = {i: ranked(rows, schema)[:top] for i, rows in exact.items()}
        incomplete = [i for i in bounded if len(exact[i]) < top]
        if incomplete:
            raise RuntimeError(f'exact lists below {top} rows for bounded queries {incomplete[:5]}')
        # Optional cross-check of the single pass against a plain exact scan (the database's own order) for the first queries.
        for i in range(min(args.verify_exact, len(queries))):
            plain = [(r[0], float(r[1])) for r in plain_exact(queries[i][1])]
            if plain != exact[i]:
                raise RuntimeError(f'the single exact pass differs from a plain exact scan for query {i}')
        # Diagnostics (not the rule): each neighbour's session and cohort (root: a generation without a lineage version or
        # version 0; lineage: a lineage version >= 1, an incremental publication's rows); for an after run, whether the
        # baseline's exact neighbours are still visible.
        needed = sorted({row for rows in exact.values() for row, _ in rows} | {row for leg in legs for row, _ in leg[:top]})
        ids = literal('{' + ','.join(needed) + '}')
        version = 'g.lineage_version' if schema == 'l5' else 'NULL'
        info = {r[0]: (r[1], 'lineage' if r[2] and int(r[2]) >= 1 else 'root') for r in session.run(
            f"SELECT ch.id, ch.session_id, {version} FROM ch_search_chunks ch LEFT JOIN ch_generations g ON g.id=ch.generation WHERE ch.id = ANY({ids}::uuid[])")}
        cohort = {row: value[1] for row, value in info.items()}
        exact_ids = literal('{' + ','.join(sorted({row for rows in exact.values() for row, _ in rows})) + '}')
        content = dict(session.run(f"SELECT ch.id, md5(ch.embedding::text) FROM ch_search_chunks ch WHERE ch.id = ANY({exact_ids}::uuid[])"))
        still_visible = set()
        if baseline is not None:
            old = literal('{' + ','.join(sorted({n[0] for rows in baseline['exactNeighbours'] for n in rows})) + '}')
            still_visible = {r[0] for r in session.run(f"SELECT ch.id FROM {visible_rows(schema, dims, reader, space_sql)} AND ch.id = ANY({old}::uuid[])")}
        per_k, diagnostics = scored(legs, exact, cohort, args.seed)
        if baseline is not None:
            diagnostics['turnover'] = turnover(baseline['exactNeighbours'], [[(row, content[row], d) for row, d in exact[i]] for i in range(len(queries))], still_visible)
        query_digest = digest([v for _, v in queries])
        result = dict(probe='ann-recall-probe', probeVersion=PROBE_VERSION, reader=args.reader, schema=schema, form=form, tieBreak=list(TIE_BREAK[schema]),
                      server=server[0], pgvector=server[1], snapshotAt=server[2], profile=profile, space=space, dimensions=dims, index=index,
                      annSettings=settings, limits=limits, candidatesPerLeg=CANDIDATES_PER_LEG, ks=list(KS), seed=args.seed, queries=len(queries), trial=args.trial,
                      queryDigest=query_digest, queriesFrom=baseline['queryDigest'] if baseline else None, querySourceRows=[q[0] for q in queries],
                      visibleRows=visible, hnswScansPerLeg=[min(scans), max(scans)], legRows=[min(map(len, legs)), max(map(len, legs))],
                      shortLegs=len(short), exactPassRows=sum(len(v) for v in exact.values()), seconds=round(time.monotonic() - started, 1),
                      recall={str(k): v for k, v in per_k.items()}, diagnostics=diagnostics)
        if baseline is None:  # the baseline's query vectors, for the after run (--queries-from): derived data, operator side only
            result['queryVectors'] = [dict(sourceRow=row, vector=vector) for row, vector in queries]
            # its exact top 100 per query (row id, content hash of the stored vector, distance): for the after run's
            # turnover diagnostic; private too
            result['exactNeighbours'] = [[(row, content[row], d) for row, d in exact[i]] for i in range(len(queries))]
        committed = True
    except Aborted as reason:
        print(f'ABORTED (rolled back, nothing measured): {reason}', file=sys.stderr)
        session.close(False)
        sys.exit(2)
    finally:
        if committed:
            session.close(True)
        elif session.process.poll() is None:
            session.close(False)
    if args.out:
        write_private(args.out, result)
    print(f"ann-recall-probe: reader {args.reader}, schema {result['schema']}, {result['queries']} queries ({'reused from the baseline' if baseline else f'seed {args.seed}'}; "
          f"digest {result['queryDigest'][:12]}) over {result['visibleRows']:,} visible rows, snapshot {result['snapshotAt']}, {result['seconds']} s; "
          f"HNSW scans per leg {result['hnswScansPerLeg']}, short legs {result['shortLegs']}")
    for k in KS:
        v = result['recall'][str(k)]
        print(f"  recall@{k}: {v['credits']}/{v['of']} = {v['recall']:.4f}  95 % interval [{v['ci95'][0]:.4f}, {v['ci95'][1]:.4f}]")
    print_diagnostics(result)


def turnover(before, after, still_visible):
    """Per k, how the exact top k changed between the baseline and this run for the same query vectors. Neighbours are
    matched by the stored row's id, then by its vector's content hash with multiplicity (a piece stored again under a new
    id is the same neighbour; equal-distance distinct pieces stay distinct). Only provable classes are named: an entrant
    is `promoted` when its row was in the baseline's top 100 (visible then, below its top k), `new` when its row was not
    and it is nearer than the baseline's 100th neighbour (every visible row that near was in that top 100), else
    `unknown`; an exit is `displaced` when its row is still visible, else `gone`."""
    out = {}
    for k in KS:
        counts = dict(of=0, entrants=0, new=0, promoted=0, unknown=0, exits=0, displaced=0, gone=0)
        for old, new in zip(before, after):
            old_top, new_top = old[:k], new[:k]
            old_ids, new_ids = {r for r, _, _ in old_top}, {r for r, _, _ in new_top}
            old_rest, new_rest = [x for x in old_top if x[0] not in new_ids], [x for x in new_top if x[0] not in old_ids]
            def unmatched(rows, others):
                pool, left = collections.Counter(h for _, h, _ in others), []
                for row in rows:
                    if pool[row[1]] > 0:
                        pool[row[1]] -= 1
                    else:
                        left.append(row)
                return left
            entrants, exits = unmatched(new_rest, old_rest), unmatched(old_rest, new_rest)
            known, bound = {r for r, _, _ in old}, old[-1][2] if old else float('-inf')
            counts['of'] += len(new_top)
            counts['entrants'] += len(entrants)
            for row, _, distance in entrants:
                counts['promoted' if row in known else 'new' if distance < bound else 'unknown'] += 1
            counts['exits'] += len(exits)
            for row, _, _ in exits:
                counts['displaced' if row in still_visible else 'gone'] += 1
        out[str(k)] = counts
    return out


def print_diagnostics(result):
    """The diagnostics of a result (not the rule): recall by neighbour cohort, and the exact top-k turnover against the
    baseline that the run reused (an after run: the file that --queries-from named, whatever file a comparison is given)."""
    for k in KS:
        c = result['diagnostics']['cohorts'][str(k)]
        line = (f"  diagnostic @{k}: recall by cohort root {c['root'][0]}/{c['root'][1]}, lineage versions {c['lineage'][0]}/{c['lineage'][1]}, "
                f"ambiguous tie credits {c['ambiguous']}, unassigned ties {c['unassigned']}")
        t = result['diagnostics'].get('turnover', {}).get(str(k))
        if t:
            line += (f"; exact top-{k} turnover against the baseline that the run reused {t['entrants']}/{t['of']} (new rows {t['new']}, promoted {t['promoted']}, unknown {t['unknown']}; "
                     f"exits displaced {t['displaced']}, gone {t['gone']})")
        print(line)


def incompatible(baseline, after):
    """Why two results cannot be compared by the gate (empty: comparable)."""
    reasons = []
    for run, name in ((baseline, 'baseline'), (after, 'after')):
        if run.get('probeVersion') != PROBE_VERSION:
            reasons.append(f'{name}: probe version {run.get("probeVersion")}, not {PROBE_VERSION}')
        elif run['queries'] < GATE_MIN_QUERIES or run['trial']:
            reasons.append(f'{name}: {run["queries"]} queries{" (a trial)" if run["trial"] else ""}; the gate needs at least {GATE_MIN_QUERIES}')
    if reasons:
        return reasons
    if baseline['reader'] != after['reader']:
        reasons.append('reader: the two runs are of different readers')  # a comparison is given no reader, and its refusal names none
    for key in ('profile', 'space', 'dimensions', 'index', 'annSettings', 'candidatesPerLeg', 'ks', 'seed', 'queries'):
        if baseline[key] != after[key]:
            reasons.append(f'{key}: baseline {baseline[key]!r}, after {after[key]!r}')
    if baseline.get('indexingDefault') != after.get('indexingDefault'):
        reasons.append(f'indexingDefault: baseline {baseline.get("indexingDefault")!r}, after {after.get("indexingDefault")!r}')
    if (baseline['schema'], after['schema']) not in SCHEMA_PAIRS:
        reasons.append(f'schema variants: baseline {baseline["schema"]}, after {after["schema"]} (accepted: {sorted(SCHEMA_PAIRS)})')
    if after['queriesFrom'] != baseline['queryDigest'] or after['queryDigest'] != baseline['queryDigest']:
        reasons.append('the after run did not reuse the baseline\'s query vectors (--queries-from BASELINE)')
    return reasons


def compare(args):
    """The comparison rule (ann-recall-probe.md): a drop of the after-value below the baseline's 95 % interval at either k
    is a defect to fix. Refused (exit 3) unless the runs are comparable (incompatible)."""
    baseline, after = (json.load(open(path)) for path in (args.baseline, args.after))
    reasons = incompatible(baseline, after)
    if reasons:
        # A result names the stored form of its space's vectors; one of before the forms names none and is of the form piece.
        print(f"REFUSED: incompatible runs (the baseline is of the form {baseline.get('form', 'piece')}, the after run of the form {after.get('form', 'piece')}) —", '; '.join(reasons))
        sys.exit(3)
    print(f"comparable: reader {baseline['reader']}, schema {baseline['schema']} -> {after['schema']}, profile {baseline['profile']}, space {baseline['space']}, "
          f"{baseline['dimensions']} dimensions, {baseline['queries']} reused queries, settings {baseline['annSettings']}; visible rows "
          f"{baseline['visibleRows']:,} -> {after['visibleRows']:,}")
    if 'admittedSessions' in after:
        print('admitted sessions published under another embedding space, which the leg does not search: ' +
              ' -> '.join(f"{run['admittedSessions']['otherSpaces']:,} of {run['admittedSessions']['thisSpace'] + run['admittedSessions']['otherSpaces']:,}" for run in (baseline, after)))
    defect = False
    for k in KS:
        b, a = baseline['recall'][str(k)], after['recall'][str(k)]
        below = a['recall'] < b['ci95'][0]
        defect |= below
        print(f"recall@{k}: baseline {b['credits']}/{b['of']} = {b['recall']:.4f} [{b['ci95'][0]:.4f}, {b['ci95'][1]:.4f}]; after {a['credits']}/{a['of']} = "
              f"{a['recall']:.4f}: {'BELOW the baseline interval' if below else 'not below the baseline interval'}")
    print('DEFECT: a drop of the after-value below the baseline\'s 95 % interval — a defect to fix' if defect else 'no defect by the rule')
    print(f"diagnostics of the after run (not the rule; diagnose a defect with them before attributing it to {'L5' if after.get('form', 'piece') == 'piece' else 'the index'}):")
    print_diagnostics(after)
    sys.exit(1 if defect else 0)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest='command', required=True)
    m = sub.add_parser('measure')
    m.add_argument('--reader', required=True, help='the account whose visible rows are searched (and sampled)')
    m.add_argument('--queries', type=int, default=200, help='query vectors sampled by the baseline run (at least 200 for the gate)')
    m.add_argument('--queries-from', help='the after run: reuse exactly the query vectors saved by this baseline output')
    m.add_argument('--seed', type=int, default=20261122)
    m.add_argument('--schema', choices=('auto', 'pre-l5', 'l5', 'text'), default='auto',
                   help='auto: text where the embedding space is of the stored form text; else l5 when ch_lineage_segments exists, else pre-l5')
    m.add_argument('--indexing-default', choices=('on', 'off'),
                   help='required for an embedding space of the form text, and read for no other (no default): the deployment\'s default of an owner\'s indexing, '
                        'the service\'s configuration indexing.defaultEnabled (on where the configuration states none). It is the one literal of the leg\'s statement '
                        'that the database does not hold, and decides whose sessions the leg may find')
    m.add_argument('--space', help='the configured embedding space id (default: the reader\'s owner target\'s)')
    m.add_argument('--dimensions', type=int, help='the configured dimensions (default: of the space\'s rows)')
    m.add_argument('--work-mem', required=True,
                   help='the work_mem of the service\'s role on the database that is probed, set for the probe\'s own session (no default). The team '
                        'deployment\'s role: 64MB, by its chart and the operations text, since 2026-11-26. The default of the repository\'s PostgreSQL '
                        'module, and what the role had when the probe was written: 4MB')
    m.add_argument('--max-seconds', type=float, default=900, help='time budget of the whole transaction')
    m.add_argument('--statement-seconds', type=float, default=300)
    m.add_argument('--lock-seconds', type=float, default=5)
    m.add_argument('--idle-seconds', type=float, default=60, help='idle_in_transaction_session_timeout inside the transaction (a backstop)')
    m.add_argument('--no-transaction-timeout', action='store_true',
                   help='development: the probe sets no transaction_timeout of its own (below PostgreSQL 17 there is none to set). It clears none: one that '
                        'the role or the database gives stays in force')
    m.add_argument('--max-table-rows', type=int, default=20_000_000, help='abort before any scan when ch_search_chunks is estimated larger')
    m.add_argument('--max-exact-rows', type=int, default=2_000_000, help='abort when the exact pass returns more rows')
    m.add_argument('--exact-seconds', type=float,
                   help='schema text: a limit for the projection that follows the first block range of the exact pass\'s read of the vector table, beside the budget '
                        '(default: the budget left alone). The pass ends after that range where its seconds and those projected for the other ranges are together more '
                        'than this. It ends no pass that goes on for longer than was projected (the statement limit and the budget do), and a table of one range '
                        'has no projection')
    m.add_argument('--max-short', type=int, default=5, help='abort when more legs return fewer than 100 rows (each costs an exact scan)')
    m.add_argument('--verify-exact', type=int, default=0,
                   help='one more plain exact scan for each of the first N queries, held equal to the query\'s exact list: a cross-check of the single exact pass '
                        'for a query that took the pass; for a query whose leg was short the list is that scan already, which is only made a second time')
    m.add_argument('--dsn', help='a libpq connection string or service (default: the PG* environment)')
    m.add_argument('--out', help='write the result as JSON (mode 600; a baseline\'s holds its query vectors)')
    m.add_argument('--trial', action='store_true', help='allow fewer than 200 queries (development only)')
    c = sub.add_parser('compare')
    c.add_argument('baseline')
    c.add_argument('after')
    args = parser.parse_args()
    measure(args) if args.command == 'measure' else compare(args)


if __name__ == '__main__':
    main()

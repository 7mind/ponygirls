#!/usr/bin/env python3
"""Question: can a generation be written in batches that are resumable after a crash at any point, without a batch
ever being visible twice and without a superseded attempt's late rows becoming visible, on the tables of the design's
section 5.1 and by the rule of its section 5.7?

The rule: every batch is staged under a stage id of its own; a small unit then records that stage (and advances the
resume point) if the claim is still current; the switch names exactly the recorded stages. A stage is recorded only
after every INSERT under it was acknowledged. Cases, in one generation of 4 batches of 10 rows:
  (a) batch 2 is staged and acknowledged, the worker dies before its record: the resumed run stages it again;
  (b) the INSERT of batch 3 has an unknown outcome: the stage is abandoned, the batch staged under a new one, and the
      first INSERT lands afterwards;
  (c) the attempt is superseded before batch 4: its late batch lands before the switch and once more after it;
  (d) an acknowledged staged INSERT is delivered a second time under its token.
Run from the repository root: python3 docs/drafts/20261130-1730-clickhouse-storage-design/18_staged_batches.py
"""
import json, os, re
import chlab

r = chlab.Report("18 staged batches of a generation: resumable, never twice, never late")
with chlab.server("batches") as s:
    r.note("server", s.version())
    doc = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "20261130-1730-clickhouse-storage-design.md")).read()
    ddl = re.search(r"### 5\.1 Tables.*?```sql\n(.*?)```", doc, re.S).group(1)
    for statement in [x.strip() for x in "\n".join(l.split("--")[0] for l in ddl.splitlines()).replace("<db>", "default").split(";") if x.strip()]:
        s.q(statement)
    s.q("INSERT INTO incarnation VALUES ('w', 1)")

    def stage(name, batch, token=None):
        """The staged INSERT of one batch: 10 rows under the stage, sent under a token of the statement."""
        rows = [dict(namespace="ns", source="gen", stage=name, ordinal=batch * 100 + i, chunk_id=f"b{batch}-{i}", body=f"passage {batch}-{i}") for i in range(10)]
        s.q("INSERT INTO head_chunks FORMAT JSONEachRow", "".join(json.dumps(x) + "\n" for x in rows), async_insert=0, insert_deduplication_token=token or f"{name}/1")
    def state(h, kind, key):
        got = s.rows(f"SELECT body FROM control WHERE kind='{kind}' AND key='{key}' AND seq <= {h} ORDER BY seq DESC LIMIT 1")
        return json.loads(got[0][0]) if got else None
    def head():
        return int(s.one("SELECT ifNull((SELECT seq FROM control WHERE kind='commit' ORDER BY key DESC LIMIT 1), 0)"))
    def commit(rows):
        """One unit: lands in the slot after the head it read, or reports that the slot was taken."""
        h = head(); k = h + 1
        base = dict(commit_id=f"c{k}-{len(rows)}", prev=h, void=0, writer="w", issued_at=s.one("SELECT toString(now64(3))"), valid_until="2299-12-31 00:00:00.000")
        block = [dict(seq=k, kind="commit", key=f"{k:020d}", **base)] + [dict(seq=k, kind=kind, key=key, body=json.dumps(body), a2=a2, **base) for kind, key, body, a2 in rows]
        s.q("INSERT INTO control FORMAT JSONEachRow", "".join(json.dumps(x) + "\n" for x in block), async_insert=0, max_threads=1, max_insert_threads=1, insert_deduplication_token=f"slot-{k}")
        return k
    def record(fence, batch, name):
        """The unit that records a staged batch: only for the current claim, only as the next batch."""
        job = state(head(), "job", "J")
        if job["fence"] != fence: return "stale-claim"
        if job["resume"] != batch - 1: return "not-next"
        commit([("job", "J", dict(fence=fence, resume=batch), []), ("batch", f"J/{batch:04d}", dict(stage=name, rows=10), [])])
        return "recorded"

    commit([("job", "J", dict(fence=3, resume=0), [])])                         # the claim of attempt 1 (fence 3)
    stage("s1", 1); r.check("batch 1: staged, then recorded", "recorded", record(3, 1, "s1"))
    stage("s2-first", 2)                                                        # (a) acknowledged; the worker dies before the record
    r.check("(a) the resumed run reads the resume point", 1, state(head(), "job", "J")["resume"])
    stage("s2", 2); r.check("(a) batch 2 staged again under a new stage and recorded", "recorded", record(3, 2, "s2"))
    stage("s3", 3); r.check("(b) batch 3 under a new stage after an INSERT of unknown outcome, recorded", "recorded", record(3, 3, "s3"))
    stage("s3-unknown", 3)                                                      # (b) the first INSERT lands only now
    commit([("job", "J", dict(fence=4, resume=state(head(), "job", "J")["resume"]), [])])   # (c) attempt 2 claims: fence 4, same resume point
    r.check("(c) attempt 2 continues after the batches attempt 1 recorded", 3, state(head(), "job", "J")["resume"])
    stage("s4-old", 4)                                                          # (c) attempt 1's batch 4 lands late, before the switch
    r.check("(c) attempt 1's record of its batch 4", "stale-claim", record(3, 4, "s4-old"))
    stage("s4", 4); r.check("(c) attempt 2 stages and records batch 4", "recorded", record(4, 4, "s4"))
    recorded = [x[0] for x in s.rows(f"SELECT JSONExtractString(argMax(body, seq), 'stage') FROM control WHERE kind='batch' AND startsWith(key, 'J/') AND seq <= {head()} GROUP BY key ORDER BY key")]
    switch = commit([("generation", "G", dict(job="J"), recorded), ("job", "J", dict(fence=4, resume=4, state="Complete"), [])])   # the switch names the recorded stages
    stage("s4-old", 4, token="s4-old/2")                                        # (c) and once more after the switch
    stage("s1", 1)                                                              # (d) the acknowledged INSERT of batch 1, delivered again under its token

    VISIBLE = """SELECT count(), uniqExact(ordinal), groupUniqArray(stage) FROM head_chunks WHERE namespace='ns'
                 AND (source, stage) IN (SELECT 'gen', arrayJoin(argMax(a2, seq)) FROM control WHERE kind='generation' AND key='G' AND seq <= {h})"""
    got = s.rows(VISIBLE.format(h=head()))[0]
    r.check("the stages the switch named", ["s1", "s2", "s3", "s4"], recorded)
    r.check("rows visible through the generation: 40, each ordinal once, from the named stages only", [40, 40, ["s1", "s2", "s3", "s4"]], [int(got[0]), int(got[1]), sorted(got[2])])
    r.check("nothing is visible at the snapshot before the switch", 0, int(s.rows(VISIBLE.format(h=switch - 1))[0][0]))
    r.check("rows in the table under stages nothing names [stage, rows]", [["s2-first", 10], ["s3-unknown", 10], ["s4-old", 20]], s.rows("SELECT stage, count() FROM head_chunks WHERE stage NOT IN ('s1','s2','s3','s4') GROUP BY stage ORDER BY stage"))
    r.check("(d) rows under the stage whose INSERT was delivered twice", 10, int(s.one("SELECT count() FROM head_chunks WHERE stage='s1'")))
r.done()

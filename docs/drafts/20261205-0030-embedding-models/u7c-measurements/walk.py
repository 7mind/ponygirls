#!/usr/bin/env python3
"""Unit U7c, measurements W 1 to W 3: what stands in for the walk, since the command does not exist.

Writes a psql script: for each session one unit of CC.R8 with the statements that CC.R4, CC.R5 and CC.R9 name, in
their order and with the server's texts (PublishedDecisions.scala:51-55, :73-93, :103-110, :133; RevisionContent.scala:
28-29, :33, :41-44, :80, :141-148; the row of U7.R5 as reading c7 has it, for one source). The ids are literals, so
each statement is planned each time, as a statement that the server prepares for one execution is.
NOT in it: the cut of the windows, the hashes, the decoding and the application of a decision (the JVM's work), and
the wait for a connection. A read of messages is 64 messages (no message here is above the size of one run).

Usage: walk.py SESSIONS.tsv MODE SELECTION
  MODE       savepoint (CC.R9) | held (the two settings set at each read and left) | reads-savepoint | reads-held
             (the reads of the messages alone) | plans (EXPLAIN of each kind of statement, at the last window) |
             ruled (CC.R9's savepoint, and CC.R21's order: at a unit's first expected window the chain's statement
             once and the statement of `verified` once for each job of the chain; then the decision's row a window)
  SELECTION  all | every:N | only:I,J,...
"""
import hashlib, sys, uuid

P1 = "'" + "1" * 64 + "'"
def sid(prefix, i, v): return "'" + str(uuid.UUID(hashlib.md5(f"{prefix}{i}.{v}".encode()).hexdigest())) + "'"

def row(s):
    return f"""WITH n AS MATERIALIZED (SELECT NULL::text AS profile, NULL::text AS embedding_space, p.policy, p.descriptor FROM ch_index_profiles p WHERE p.profile={P1}),
x_moved AS MATERIALIZED (SELECT t.owner, t.profile AS earlier FROM ch_owner_targets t JOIN ch_index_profiles p ON p.profile=t.profile CROSS JOIN n
  WHERE t.profile IS DISTINCT FROM n.profile AND p.policy=n.policy AND p.descriptor=n.descriptor AND p.embedding_space IS DISTINCT FROM n.embedding_space)
SELECT s.owner,s.id,j.state,
  EXISTS(SELECT 1 FROM ch_generations g JOIN ch_index_profiles gp ON gp.profile=g.profile WHERE g.id=s.published AND g.revision=s.revision AND gp.policy=n.policy AND gp.descriptor=n.descriptor),
  EXISTS(SELECT 1 FROM ch_generations g WHERE g.id=s.published AND g.profile=n.profile AND g.revision=s.revision)
FROM x_moved m CROSS JOIN n JOIN ch_sources s ON s.owner=m.owner AND NOT s.tombstone
LEFT JOIN ch_jobs j ON j.session_id=s.id AND j.revision=s.revision AND j.profile=m.earlier WHERE s.id={s};"""
def resolve(s, rev): return f"SELECT epoch,message_count,raw_bytes FROM ch_revisions WHERE session_id={s} AND revision={rev};"
def envelope(s, rev, legacy):
    stored = "snapshot-'messages'-'files'" if legacy else "envelope"
    return f"""SELECT {stored}||'{{"messages":[],"files":[]}}'::jsonb,binding_id FROM ch_revisions WHERE session_id={s} AND revision={rev};"""
def info(s, rev): return f"SELECT message_count FROM ch_revision_info WHERE session_id={s} AND revision={rev};"
def published(s, rev):
    return f"""SELECT p.id,p.revision,pr.message_count FROM ch_sources s JOIN ch_generations p ON p.id=s.published
 JOIN ch_index_profiles held ON held.profile=p.profile
 JOIN ch_index_profiles claimed ON claimed.profile={P1} AND claimed.policy=held.policy AND claimed.descriptor=held.descriptor
 JOIN ch_revisions pr ON pr.session_id=s.id AND pr.revision=p.revision JOIN ch_revisions cr ON cr.session_id=s.id AND cr.revision={rev}
 WHERE s.id={s} AND (p.revision=cr.revision OR (pr.epoch IS NOT NULL AND pr.epoch=cr.epoch AND pr.message_count<=cr.message_count))
 AND NOT EXISTS(SELECT 1 FROM ch_reindex_members m WHERE m.job_id={sid('none', 0, 0)} AND m.run_id={sid('none', 0, 1)});"""
def publication(s):
    return f"""SELECT p.id,held.embedding_space<>claimed.embedding_space FROM ch_sources s JOIN ch_generations p ON p.id=s.published
 JOIN ch_index_profiles held ON held.profile=p.profile
 JOIN ch_index_profiles claimed ON claimed.profile={P1} AND claimed.policy=held.policy AND claimed.descriptor=held.descriptor WHERE s.id={s};"""
def chain(g):
    return f"""SELECT g.id,coalesce(g.lineage_version,0),l.parent,pl.last_window,j.id,g.run_id,g.session_id=p.session_id AND g.profile=p.profile,
 r.binding_id IS NOT NULL AND coalesce(r.envelope->>'digest',r.snapshot->>'digest') IS NOT NULL
 FROM ch_generations p JOIN ch_generations g ON g.id=p.id OR (p.lineage_version IS NOT NULL AND g.lineage=p.lineage AND g.lineage_version<=p.lineage_version)
 LEFT JOIN ch_generation_lineage l ON l.generation=g.id LEFT JOIN ch_generation_lineage pl ON pl.generation=l.parent
 LEFT JOIN ch_jobs j ON j.session_id=g.session_id AND j.revision=g.revision AND j.profile=g.profile
 LEFT JOIN ch_revisions r ON r.session_id=g.session_id AND r.revision=g.revision
 WHERE p.id={g} ORDER BY 2;"""
def held(j, r, w):
    return f"SELECT input_hash,output_hash,value,content_hash IS NOT NULL AS keyed FROM ch_index_checkpoints WHERE job_id={j} AND run_id={r} AND stage='Annotation' AND window_ordinal={w} AND part=0;"
def verified(j, s):
    return f"""SELECT j.profile,r.binding_id,coalesce(r.envelope->>'digest',r.snapshot->>'digest') FROM ch_jobs j
 JOIN ch_revisions r ON r.session_id=j.session_id AND r.revision=j.revision
 JOIN ch_index_profiles held ON held.profile=j.profile
 JOIN ch_index_profiles claimed ON claimed.profile={P1} AND claimed.policy=held.policy AND claimed.descriptor=held.descriptor
 WHERE j.id={j} AND j.session_id={s};"""
def stored(i, kind, messages):
    if kind == "L": return f"(SELECT position,message_id,value FROM ch_messages WHERE session_id={sid('s', i, 0)} AND revision=1)"
    return f"(SELECT position,message_id,value FROM ch_epoch_messages WHERE epoch={sid('e', i, 0)} AND position<{messages})"
def sizes(src, start, n): return f"SELECT position,octet_length(value::text) FROM {src} m WHERE position>={start} ORDER BY position LIMIT {n};"
def values(src, start, n): return f"SELECT position,value FROM {src} m WHERE position>={start} AND position<{start + n} ORDER BY position;"
KEYED = ["SET LOCAL enable_sort = off;", "SET LOCAL enable_incremental_sort = off;"]

def read(out, mode, src, kind, start, n):
    save = mode.endswith("savepoint") or mode == "ruled"
    if save: out.append("SAVEPOINT r;")
    if kind != "L": out.extend(KEYED)          # StoredMessages.keyed: an epoch's rows only
    out.append(sizes(src, start, n)); out.append(values(src, start, n))
    if save: out.extend(["ROLLBACK TO SAVEPOINT r;", "RELEASE SAVEPOINT r;"])

def unit(i, kind, windows, messages, k, mode):
    s = sid("s", i, 0); rev = k if kind == "E" else 2 if kind == "B" else 1
    out = ["SELECT extract(epoch from clock_timestamp()) AS t0 \\gset", "BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;",
           "SELECT current_setting('transaction_read_only'),current_setting('transaction_isolation');"]
    reads = 0
    walked = kind in ("E", "L")
    if not mode.startswith("reads"):
        out.append(row(s))
        if not (kind == "N" and i % 39 < 33):  # a Failed job is carried; every other row here is a queued job
            out += [resolve(s, rev), envelope(s, rev, kind in ("L", "B"))]
            if kind in ("L", "B"): out.append(info(s, rev))
            out += [published(s, rev), publication(s)]
    if walked:
        src = stored(i, kind, messages); g = sid("g", i, k - 1); fetched = 0
        for w in range(windows):
            need = min(messages, -(-(w + 1) * messages // windows) + 1)
            while fetched < need:
                n = min(64, messages - fetched); read(out, mode, src, kind, fetched, n); fetched += n; reads += 1
            if not mode.startswith("reads"):
                v = min(k - 1, ((w + 1) * k + windows - 1) // windows - 1)
                if mode == "ruled":
                    if w == 0: out += [chain(g)] + [verified(sid("j", i, x), s) for x in range(k)]
                    out.append(held(sid("j", i, v), sid("r", i, v), w))
                else: out += [chain(g), held(sid("j", i, v), sid("r", i, v), w), verified(sid("j", i, v), s)]
    out += ["COMMIT;", "SELECT round((extract(epoch from clock_timestamp())-:t0)::numeric,4) AS dt \\gset",
            f"\\echo {i} {kind} {windows} {k} {messages} {reads} :dt"]
    return out

def plans(i, kind, windows, messages, k, label):
    s = sid("s", i, 0); rev = k if kind == "E" else 1; w = windows - 1; v = k - 1; src = stored(i, kind, messages)
    probes = [("row of U7.R5", row(s), ""), ("resolve", resolve(s, rev), ""), ("claimed", envelope(s, rev, kind == "L"), ",SERIALIZE TEXT"),
              ("published", published(s, rev), ""), ("publication", publication(s), ""),
              ("sizes of 64 messages", sizes(src, 0, min(64, messages)), ""), ("values of 64 messages", values(src, 0, min(64, messages)), ",SERIALIZE TEXT"),
              ("chain", chain(sid("g", i, k - 1)), ""), ("decision", held(sid("j", i, v), sid("r", i, v), w), ",SERIALIZE TEXT"), ("verified", verified(sid("j", i, v), s), "")]
    out = []
    for setting in ("default", "held"):
        out.append("BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;")
        if setting == "held": out.extend(KEYED)
        for name, sql, more in probes:
            out.append(f"\\echo ## {label} | {setting} | {name}"); out.append(f"EXPLAIN (ANALYZE,BUFFERS{more}) {sql}")
        out.append("COMMIT;")
    return out

def main():
    path, mode, selection = sys.argv[1:4]
    rows = [(int(a), b, int(c), int(d), int(e)) for a, b, c, d, e in (line.split() for line in open(path))]
    order = sorted(rows, key=lambda r: hashlib.md5(f"s{r[0]}.0".encode()).hexdigest())   # the order of the sources' ids
    if selection.startswith("every:"): order = order[::int(selection[6:])]
    elif selection.startswith("only:"):
        wanted = [int(x) for x in selection[5:].split(",")]; order = [r for x in wanted for r in rows if r[0] == x]
    w = sys.stdout.write
    w("\\set ON_ERROR_STOP 1\n")
    if mode == "plans":
        for r in order: w("\n".join(plans(*r, f"{r[1]} windows={r[2]} chain={r[4]}")) + "\n")
        return
    w("\\o /dev/null\n")
    for r in order: w("\n".join(unit(*r, mode)) + "\n")

main()

# Experiments of the specification of unit SV (stored vectors of a `text` space)

Each runs on a PostgreSQL 18.7 cluster of the unit's own, with pgvector 0.8.7 from the repository's shell, in a
directory made with `mktemp` under the data directory that the unit's brief names; never on a service's database.
Inside `nix develop .#chronicle`, with `SV0_DIR` set to that directory:

    # M1
    cluster.sh init; cluster.sh start; cluster.sh psql -d postgres -c 'CREATE DATABASE sv0'
    m1-repeat.sh 20 sv0 200 1000 > m1-output.txt
    # M2 to M7 on synthetic rows: a dry run of the scripts, seconds, figures of no meaning
    cluster.sh psql -d postgres -c 'CREATE DATABASE dry'
    cluster.sh psql -d dry -f load-synthetic.sql; cluster.sh psql -d dry -f forms.sql
    for m in m2 m2r m3 m4 m7 m6; do measure.py dry OUT $m; done; m5-concurrency.sh dry; measure.py dry OUT m5
    # M2 to M7 on the benchmark's sample: the cluster is made again with the index benchmark's settings
    run-sample.sh <index>/full OUT > run.log
    cluster.sh stop; cluster.sh destroy

`<index>` is the directory of unit B2's prepared sets (`benchmark-index-prefix.md`, section 9). Its COPY files hold
the sample's vectors with a row number and a session's place, the queries' vectors, and for each query its 50
nearest pieces by exact search; no text. They are the team's private data. The scripts load them into the unit's
own cluster and print and write counts, sizes, the names of plans' nodes and times, and nothing else: a statement
names a query by its number and reads its vector by a sub-select, an `EXPLAIN` is asked without `VERBOSE` and
only its nodes' names, rows, buffers and times are kept. The sample is of one owner; a vector row of the form
`text` is keyed by the owner and the text's key, and every row here has one made-up owner's id of 36 characters.

| File | What |
|---|---|
| `cluster.sh` | the owned cluster: `init`, `start`, `stop`, `destroy`, `psql`; no TCP, the socket in `SV0_DIR` |
| `m1-short-scan.sql`, `m1-repeat.sh`, `m1-output.txt` | M1: the finding's smallest reproduction of a short scan (430 rows, 330 of one vector; synthetic vectors) in today's form and twice in the form `text`, with the owner in the key: every piece of one owner, and each of the 330 pieces of an owner of its own (330 vector rows of one value); all built in one session from the same rows; 20 sessions at each of `hnsw.ef_search` 200 and 1,000. A line a session: the rows each scan returned of the 4,000 asked, and the node names of the new statement's plan. The output is of 2026-12-06; the one of 2026-12-05 (the key without the owner; commit `bee3f6dbf`) had the form `text` whole in 40 of 40 sessions too |
| `load-sample.sql`, `load-synthetic.sql` | the table `pieces(id, session, embedding vector(768))`, the queries and the reference: from the benchmark's COPY files, or 3,270 synthetic rows with a group of one vector, a group of near vectors and two vectors of one index value |
| `forms.sql` | both forms over `pieces`: today's (production's index definition over the rows) and the form `text` (`tv`: a vector for each distinct vector of the owner, 2-byte, with its index; `tp`: a reference a piece; `chunks`: the search row without its vector; the queue and its row trigger), and three shares of visible sessions (all, half, a fiftieth) as a table that a predicate probes for each piece |
| `prewarm.sql` | every relation into shared buffers before the timed sets |
| `forms-option.sql` | an option the specification names and does not take (its section 11): `tp5`, the reference with its piece's session in its index, so that a leg's predicate is decided before the search row is read |
| `measure.py` | M2: each form's candidate statement with its second ranking, production's four settings, every query with every session visible and every fifth under the two smaller shares: the windows' sizes, the ten nearest compared, the plan's node names and whether it is the ordered scan (also as a generic plan), two mirrored rounds of times; `--new-form text4b` measures the fallback of ruling 5, `--new-form text5` an option the specification does not take (`forms-option.sql`). `m2r`: each form's ten nearest pieces against the exact ten nearest of the benchmark's reference, with every session visible (counts). M3: the text with the most pieces as the query with none, one and all of its sessions visible. M4: texts of equal index values; of a text's 64 nearest other texts through the index, how many are within 1e-4, 1e-3 and 1e-2 (a sample of all texts, and every text in 101 pieces or more); the same exactly for texts in 321 pieces or more. M7: the score differences of neighbouring places among each query's ten nearest pieces by exact search, and what another stored vector within 1.2e-4 of a hit would do to its place. M6: the relations' sizes, and the vector table and index at a prefix of 256. M5: a writer's batches of new and of repeated texts in both forms, mirrored, each under the owner's lock; the removal of references by a cascade with the trigger; erasing units with their time, write-ahead log and full pages. A timed set starts only at a 1-minute load below 50 (a look a minute, at most 90; once such a wait has run out no later set waits), and records the load before and after |
| `m5-concurrency.sh` | M5, several sessions, on scratch tables of synthetic rows: what PostgreSQL does where the specification rests on it. C1, C2: an insertion beside an uncommitted one of its key, of the same owner and of another; two batches in opposite and in one order of keys. C3: the review's three transactions (two batches and an erasure) on the protocol first specified and on the amended one. C4: an erasing unit's own wait. C5 to C7: the foreign key as the last guard; a unit and a batch at READ COMMITTED and at REPEATABLE READ. C8 to C10: a cascade's rows in a row trigger and in a statement trigger; a reference's insertion and the vector row's version; a column added with a default. C11: the guarded `DROP NOT NULL` beside an open read, first and repeated. C12: what the 2-byte type takes |
| `run-sample.sh` | M2 to M7 on the sample, in order; refuses to start, and to build, at a load of 50 or more for 30 minutes. On 2026-12-06 it ran to the middle of M2 and was stopped at 00:54 UTC on the coordinator's word (a verification loaded the host): M2 ran to its end, the steps that time nothing were started by hand, and the timed ones waited for the word, which came at about 01:53 UTC. They were then run once, by hand, in this script's order with the option between: `measure.py sample OUT m3`; `measure.py sample OUT m2 --new-form text5 --thin 5 --shares half,fiftieth`; `full_page_writes` on and a checkpoint; `measure.py sample OUT m5`. `sample/run.log` has each step with its clock and load. The checkpoint that wrote the cluster's changed pages was an earlier one: dropping M1's scratch database at 01:22:45 UTC forced it (11.9 GiB in 9.5 s, by the server's log), and the one before M5 wrote 138 buffers |
| `sample/` | what the run on the sample wrote: `run.log` (the steps with their clocks and loads, the builds' times; its last line is a note written afterwards), a JSON file and the printed summary of each measurement (`m2`, `m2-reference`, `m2-text5` for the option, `m3`, `m4`, `m5`, `m6`, `m7`), `m5-concurrency.txt` |

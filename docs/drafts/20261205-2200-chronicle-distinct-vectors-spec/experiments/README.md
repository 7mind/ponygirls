# Experiments of the specification of unit SV (stored vectors of a `text` space)

Each runs on a PostgreSQL 18.7 cluster of the unit's own, with pgvector 0.8.7 from the repository's shell, in a
directory made with `mktemp` under the data directory that the unit's brief names; never on a service's database.
Inside `nix develop .#chronicle`, with `SV0_DIR` set to that directory:

    # M1 (measured)
    cluster.sh init; cluster.sh start; cluster.sh psql -d postgres -c 'CREATE DATABASE sv0'
    m1-repeat.sh 20 sv0 200 1000 > m1-output.txt
    # M2 to M6 on synthetic rows: a dry run of the scripts, seconds, figures of no meaning
    cluster.sh psql -d postgres -c 'CREATE DATABASE dry'
    cluster.sh psql -d dry -f load-synthetic.sql; cluster.sh psql -d dry -f forms.sql
    for m in m2 m3 m4 m6; do measure.py dry OUT $m; done; m5-concurrency.sh dry; measure.py dry OUT m5
    # M2 to M6 on the benchmark's sample (not yet run: it waits for the coordinator's word)
    run-sample.sh <index>/full/pieces.copy <index>/full/queries.copy OUT
    cluster.sh stop; cluster.sh destroy

`<index>` is the directory of unit B2's prepared sets (`benchmark-index-prefix.md`, section 9). Its COPY files hold
the sample's vectors with a row number and a session's place, and no text; they are the team's private data. The
scripts load them into the unit's own cluster and print and write counts, sizes, the names of plans' nodes and
times, and nothing else: a statement names a query by its number and reads its vector by a sub-select, an `EXPLAIN`
is asked without `VERBOSE` and only its nodes' names, rows, buffers and times are kept.

| File | What |
|---|---|
| `cluster.sh` | the owned cluster: `init`, `start`, `stop`, `destroy`, `psql`; no TCP, the socket in `SV0_DIR` |
| `m1-short-scan.sql`, `m1-repeat.sh`, `m1-output.txt` | M1: the finding's smallest reproduction of a short scan (430 rows, 330 of one vector; synthetic vectors) in today's form and in the form `text`, built in one session from the same rows; 20 sessions at each of `hnsw.ef_search` 200 and 1,000. A line a session: the rows each form's scan returned of the 4,000 asked, and the node names of the new statement's plan |
| `load-sample.sql`, `load-synthetic.sql` | the table `pieces(id, session, embedding vector(768))` and the queries: from the benchmark's COPY files, or 3,270 synthetic rows with a group of one vector, a group of near vectors and two vectors of one index value |
| `forms.sql` | both forms over `pieces`: today's (production's index definition over the rows) and the form `text` (`tv`: a vector a distinct vector, 2-byte, with its index; `tp`: a reference a piece; `chunks`: the search row without its vector; the queue and its row trigger), and three shares of visible sessions (all, half, a fiftieth) as a table that a predicate probes for each piece |
| `prewarm.sql` | every relation into shared buffers before the timed sets |
| `measure.py` | M2: each form's candidate statement with its second ranking, production's four settings, every query with every session visible and every fifth under the two smaller shares: the windows' sizes, the ten nearest compared, the plan's node names and whether it is the ordered scan (also as a generic plan), two mirrored rounds of times with the load before and after each set; `--new-form text4b` measures the fallback of ruling 5. M3: the text with the most pieces as the query with none, one and all of its sessions visible. M4: texts of equal index values; of a text's 64 nearest other texts through the index, how many are within 1e-4, 1e-3 and 1e-2 (a sample of all texts, and every text in 101 pieces or more); the same exactly for texts in 321 pieces or more. M6: the relations' sizes, and the vector table and index at a prefix of 256. M5: a writer's batches of new and of repeated texts in both forms, mirrored; the removal of references by a cascade with the trigger; erasing units with their time, write-ahead log and full pages |
| `m5-concurrency.sh` | M5, two sessions, on scratch tables of synthetic rows: what PostgreSQL does where the specification says "inferred" (a second insertion of an uncommitted key; two batches in opposite and in one order of keys; an erasing unit beside a writer, both ways round; a cascade's rows in a row trigger and in a statement trigger; a row lock and the row's version; a column added with a default; an erasing unit and a writer whose transaction began before another's commit, at READ COMMITTED and at REPEATABLE READ) |
| `run-sample.sh` | M2 to M6 on the sample, in order, on a cluster made again with the index benchmark's settings; refuses to start at a load of 70 or more |

M2 to M6 of the specification's section 9 are not yet measured. The scripts were run on the synthetic rows only.

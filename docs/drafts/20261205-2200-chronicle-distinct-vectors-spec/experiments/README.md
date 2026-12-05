# Experiments of the specification of unit SV (stored vectors of a `text` space)

Each runs on a PostgreSQL 18.7 cluster of the unit's own, with pgvector 0.8.7 from the repository's shell, in a
directory made with `mktemp` under the data directory that the unit's brief names; never on a service's database.
Inside `nix develop .#chronicle`, with `SV0_DIR` set to that directory:

    cluster.sh init [postgresql.conf lines ...]; cluster.sh start; cluster.sh psql -d postgres -c 'CREATE DATABASE sv0'
    m1-repeat.sh 20 sv0 200 1000 > m1-output.txt
    cluster.sh stop; cluster.sh destroy

| File | What |
|---|---|
| `cluster.sh` | the owned cluster: `init`, `start`, `stop`, `destroy`, `psql`; no TCP, the socket in `SV0_DIR` |
| `m1-short-scan.sql`, `m1-repeat.sh`, `m1-output.txt` | M1: the finding's smallest reproduction of a short scan (430 rows, 330 of one vector; synthetic vectors) in today's form and in the form `text`, built in one session from the same rows; 20 sessions at each of `hnsw.ef_search` 200 and 1,000. A line a session: the rows each form's scan returned of the 4,000 asked, and the node names of the new statement's plan |

M2 to M6 of the specification's section 9 are not yet measured.

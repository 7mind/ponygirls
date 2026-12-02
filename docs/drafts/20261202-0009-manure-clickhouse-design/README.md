# Experiments of `../20261202-0009-manure-clickhouse-design.md`

Section 13 of the design lists them with what each shows; `results/` holds the raw output of the one run of each.
Not production code. Each script runs against the ClickHouse server that `nix/tests/with-owned-clickhouse.py` owns
(26.10.4.207, the flake's nixpkgs build), from the repository root inside `nix develop .#chronicle`:

    python3 nix/tests/with-owned-clickhouse.py --child-timeout-seconds=600 \
      python3 docs/drafts/20261202-0009-manure-clickhouse-design/01_store_identity.py
    python3 nix/tests/with-owned-clickhouse.py --child-timeout-seconds=1500 \
      python3 docs/drafts/20261202-0009-manure-clickhouse-design/02_catalogue.py
    python3 nix/tests/with-owned-clickhouse.py --child-timeout-seconds=900 \
      python3 docs/drafts/20261202-0009-manure-clickhouse-design/03_sweep.py

All import `../20261201-1717-chronicle-clickhouse-design/lab.py` (the engine's statements, settings and tables over
one kept connection), reused unchanged. The raw outputs end with the wrapper's `exit 0`.

`check_citations.py`: run from the repository root; checks that every `[R path:line]` of the design names a file
that has those lines.

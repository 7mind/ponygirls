# Experiments of `../20261201-1717-chronicle-clickhouse-design.md`

Section 6 of the design lists them with what each shows; `results/` holds the raw output of the kept runs. Not
production code. Each script runs against the ClickHouse server that `nix/tests/with-owned-clickhouse.py` owns
(26.10.4.207, the flake's nixpkgs build), from the repository root inside `nix develop .#chronicle`:

    python3 nix/tests/with-owned-clickhouse.py --child-timeout-seconds=1600 \
      python3 docs/drafts/20261201-1717-chronicle-clickhouse-design/01_unit_costs.py 100

`lab.py`: the engine's statements and settings over one kept connection, the two deletes of a collection pass.
`check_citations.py`: run from the repository root; checks that the design's cited files have the cited lines.

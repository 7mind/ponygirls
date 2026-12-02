# Experiments of `../20261202-0055-blabber-clickhouse-design.md`

Section 11 of the design says what the one experiment shows and what it reused; `results/` holds the raw output of
the run the design cites. Not production code. It runs against the ClickHouse server that
`nix/tests/with-owned-clickhouse.py` owns (26.10.4.207, the flake's nixpkgs build), from the repository root:

    nix develop .#chronicle --command python3 nix/tests/with-owned-clickhouse.py --child-timeout-seconds=1200 \
      python3 docs/drafts/20261202-0055-blabber-clickhouse-design/01_reads_and_ack_batches.py

- `01_reads_and_ack_batches.py`: Blabber's hot reads and the unit that writes N acknowledgements, in the layout of the
  design's section 2. It imports `lab.py` of `../20261201-1717-chronicle-clickhouse-design/` (the engine's statements
  and settings over one kept connection).
- `check_citations.py`: run from the repository root; checks that the design's cited files exist and have the cited
  lines.

# Format migrations so far

Three times now a flat file of ours changed its format, and each time it went the same way.

## 1. Ledger: tab-separated to CSV (0.2.0)

- Wrote the new reader beside the old one; `read_ledger` tried CSV first and fell back to tabs.
- Added a test file in each format with the same entries and one test asserting both readers agree.
- Shipped one release with both readers and a warning on the old format.
- Converted the real file with a one-off script kept under `scripts/once/`, checked `balance` before and after.
- Removed the old reader and the fallback in the next release; kept the conversion script for a release more.

## 2. Rates: semicolons and decimal commas to plain CSV (0.3.0)

- New reader beside the old one, old one as fallback.
- Same-content fixtures in both formats, one agreement test.
- One release with both and a warning.
- One-off conversion script, totals compared before and after.
- Old reader removed one release later.

## 3. Statement files: bank layout v1 to v2 (0.4.0)

- Reader for v2 beside v1, selected by the header row, v1 as fallback.
- Fixtures in both layouts with the same rows, agreement test.
- Both shipped for one release, warning on v1.
- No conversion needed (statements are inputs), but the same before/after comparison on an import of both.
- v1 reader removed in the following release.

## What went wrong when we skipped a step

In the rates migration the agreement test was written after the conversion; a rounding difference in three rates
was found two weeks later. Since then the agreement test comes before any real file is converted.

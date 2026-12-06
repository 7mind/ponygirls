#!/usr/bin/env python3
"""The legs of Chronicle's contract suites and the suites of its ClickHouse storage, counted: the tables and the
numbers of the README's "Tests." paragraph under "Storage on ClickHouse". A slice that adds a leg, a case or a part
makes them again with this script and does not edit them by hand.

usage: python3 chronicle/scripts/clickhouse-legs.py [--waiting] <directory of JUnit XML>...

The directories hold the JUnit XML of the two lanes: of chronicle/scripts/test-postgres.sh (the in-memory and the
PostgreSQL legs) and of chronicle/scripts/test-clickhouse.sh (the ClickHouse legs and the storage's own suites).
Each lane writes chronicle/target/test-reports and first moves what was there into its own run's directory
(chronicle/target/validation-runs/<run>/previous-test-reports). So after the PostgreSQL lane and then the
ClickHouse lane:

  python3 chronicle/scripts/clickhouse-legs.py chronicle/target/validation-runs/<the ClickHouse run>/previous-test-reports \\
      chronicle/target/test-reports

A suite that two directories report is counted from the later one.

Read from the test sources, and kept nowhere in this script: which suites are the legs of which contract (a class
that extends a contract with MemoryAdapter, PostgresAdapter or ClickHouseAdapter); which suites are the ClickHouse
storage's own (the other suites of chronicle/storage/clickhouse); the parts of the archive that the ClickHouse
storage has (ClickHouseAdapter.parts); and the parts each contract case is registered with (`on(parts)(name)`), from
which the registrations that wait on ClickHouse follow, by the part they wait for.

Prints Markdown. --waiting: also every registration that waits, with the parts it waits for. The exit status is 1
when a leg on ClickHouse or a suite of the storage has no report in the directories given, or a report tells of a
failure, an error or a skipped case.
"""
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

ROOT = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..'))
TESTS = os.path.join(ROOT, 'chronicle', 'server', 'src', 'test', 'scala', 'chronicle')
STORES = ('memory', 'postgres', 'clickhouse')
ADAPTERS = {'MemoryAdapter': 'memory', 'PostgresAdapter': 'postgres', 'ClickHouseAdapter': 'clickhouse'}


def sources():
    """Every test source with its package and its text, in the order of the paths."""
    found = []
    for path in sorted(glob.glob(os.path.join(TESTS, '**', '*.scala'), recursive=True)):
        text = open(path, encoding='utf-8').read()
        package = re.search(r'(?m)^package ([\w.]+)', text)
        found.append((path, package.group(1) if package else 'chronicle', text))
    return found


def legs(files):
    """contract -> store -> the suites that are its legs there, by their full names; and contract -> its source."""
    found, where = {}, {}
    leg = re.compile(r'class (\w+) extends (\w+)\((?:[\w.]*\.)?(MemoryAdapter|PostgresAdapter|ClickHouseAdapter)\)')
    for path, package, text in files:
        for suite, contract, adapter in leg.findall(text):
            found.setdefault(contract, {store: [] for store in STORES})[ADAPTERS[adapter]].append(package + '.' + suite)
    for path, package, text in files:
        for contract in found:
            if re.search(r'abstract class %s\b' % contract, text):
                where[contract] = text
    return found, where


def own(files, known):
    """The suites of the ClickHouse storage's own: the suites of chronicle/storage/clickhouse that are no leg."""
    found = []
    for path, package, text in files:
        if os.sep + os.path.join('storage', 'clickhouse') + os.sep in path:
            for suite in re.findall(r'(?m)^(?:final )?class (\w+) extends munit\.FunSuite', text):
                if package + '.' + suite not in known:
                    found.append(package + '.' + suite)
    return found


def parts_of_clickhouse(files):
    for path, package, text in files:
        if path.endswith('ClickHouseAdapter.scala'):
            line = re.search(r'override val parts[^\n]*', text)
            if line:
                return set(re.findall(r'StorePart\.(\w+)', line.group(0)))
    sys.exit('ClickHouseAdapter.parts was not found in the test sources')


def registrations(contract, where):
    """The cases of a contract as its source registers them: (the parts, the name, whether the name is written over
    values) for each `on(parts)(name)`, and the number of cases registered without a part. The third is 'some' for a
    registration whose parts depend on the value it is written over (`if(value) StorePart.A else StorePart.B`): it is
    counted for every part it names, and of its cases those wait whose value asks for a part that the store lacks."""
    text = where[contract]
    start = re.search(r'abstract class %s\b' % contract, text).start()
    later = [found.start() for found in re.finditer(r'(?m)^abstract class \w+', text) if found.start() > start]
    body = text[start:min(later) if later else len(text)]
    for marker in ('\nfinal class ', '\nclass '):
        if marker in body:
            body = body[:body.index(marker)]
    # The parts are an expression: a list of parts, or a list with further parts (`worked++List(StorePart.Accounts)*`).
    by_part = [(sorted(set(re.findall(r'StorePart\.(\w+)', parts))), name, 'some' if re.search(r'\bif\s*\(', parts) else bool(interpolated))
               for parts, interpolated, name in re.findall(r'\bon\(((?:[^()]|\([^()]*\))*)\)\((s?)"((?:[^"\\]|\\.)*)"', body)]
    plain = len(re.findall(r'(?m)^\s*(?:\w+(?:\.\w+)*\.foreach \{ \w+ => )?test\(s?"', body))
    return by_part, plain


def reports(directories):
    found = {}
    for directory in directories:
        paths = glob.glob(os.path.join(directory, '*.xml'))
        if not paths:
            sys.exit('no JUnit XML in %s' % directory)
        for path in paths:
            suite = ET.parse(path).getroot()
            found[suite.get('name')] = tuple(int(suite.get(field) or 0) for field in ('tests', 'failures', 'errors', 'skipped'))
    return found


def main(arguments):
    waiting = '--waiting' in arguments
    directories = [argument for argument in arguments if argument != '--waiting']
    if not directories or any(argument.startswith('-') for argument in directories):
        sys.exit(__doc__)
    files = sources()
    contracts, where = legs(files)
    has = parts_of_clickhouse(files)
    ran = reports(directories)
    missing = []

    def cases(suites, required=False):
        if not suites:
            return 'no leg'
        if required:
            missing.extend(suite for suite in suites if suite not in ran)
        return '+'.join(str(ran[suite][0]) if suite in ran else '-' for suite in suites)

    with_leg = [contract for contract in contracts if contracts[contract]['clickhouse']]
    without = sorted(contract for contract in contracts if not contracts[contract]['clickhouse'])
    listed, by_part = [], {}
    print('| Contract | In memory | PostgreSQL | ClickHouse | Registrations that wait on ClickHouse, by the part they wait for |')
    print('|---|---|---|---|---|')
    for contract in sorted(with_leg):
        registered, plain = registrations(contract, where)
        wait = [(sorted(set(parts) - has), name, interpolated) for parts, name, interpolated in registered if set(parts) - has]
        counted = {}
        for parts, name, interpolated in wait:
            for part in parts:
                counted[part] = counted.get(part, 0) + 1
                by_part[part] = by_part.get(part, 0) + 1
        listed.append((contract, len(registered), plain, wait))
        told = 'none' if not wait else '%d: %s' % (len(wait), ', '.join('%s %d' % (part, counted[part]) for part in sorted(counted)))
        print('| `%s` | %s | %s | %s | %s |' % (contract, cases(contracts[contract]['memory']), cases(contracts[contract]['postgres']),
                                                cases(contracts[contract]['clickhouse'], required=True), told))
    leg_suites = [suite for contract in with_leg for suite in contracts[contract]['clickhouse']]
    alone = own(files, {suite for contract in contracts for store in STORES for suite in contracts[contract][store]})
    print()
    print('| Suite of the ClickHouse storage alone | Cases |')
    print('|---|---|')
    for suite in alone:
        print('| `%s` | %s |' % (suite.rsplit('.', 1)[1], cases([suite], required=True)))
    lane = sorted(suite for suite in ran if 'ClickHouse' in suite.rsplit('.', 1)[1])
    unlisted = [suite for suite in lane if suite not in leg_suites and suite not in alone]
    print()
    print('The ClickHouse lane: %d suites, %d cases: %d legs of %d contracts with %d cases, and %d suites of the storage alone with %d.' % (
        len(lane), sum(ran[suite][0] for suite in lane), len(leg_suites), len(with_leg), sum(ran[suite][0] for suite in leg_suites if suite in ran),
        len(alone), sum(ran[suite][0] for suite in alone if suite in ran)))
    print('The ClickHouse storage has the parts %s. Registrations that wait, by part (one that waits for two counts for each): %s.' % (
        ', '.join(sorted(has)), ', '.join('%s %d' % (part, by_part[part]) for part in sorted(by_part)) or 'none'))
    print('Contract suites without a leg on ClickHouse: %s.' % ', '.join('`%s`' % contract for contract in without))
    if waiting:
        for contract, registered, plain, wait in listed:
            print()
            print('%s: %d registrations by part and %d without a part; %d wait:' % (contract, registered, plain, len(wait)))
            for parts, name, interpolated in wait:
                print('  - %s%s\n      waits for: %s' % (name[:150] + ('...' if len(name) > 150 else ''), ' (of the cases it is written over, those whose value asks for the part; the others run)' if interpolated == 'some' else ' (a case for each value it is written over)' if interpolated else '', ', '.join(parts)))
    bad = sorted(suite for suite in ran if any(ran[suite][1:]))
    if unlisted:
        print('\nReported with ClickHouse in the name and neither a leg nor a suite of the storage: %s' % ', '.join(unlisted))
    if missing:
        print('\nNo report: %s' % ', '.join(missing))
    if bad:
        print('\nWith a failure, an error or a skipped case: %s' % ', '.join(bad))
    return 1 if missing or bad or unlisted else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))

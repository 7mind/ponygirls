"""The configurations Haystack's modules render for each store selection, read as the files they are.

Usage: haystack-store-renderings-test.py RENDERINGS EXPECTED
RENDERINGS: JSON, a name to the path of a rendered configuration: postgresql (PostgreSQL alone), clickhouse (ClickHouse
alone), clickhouseWithDatabase and postgresqlWithClickhouse (both sections, each store selected in turn), external (a
ClickHouse server without a password and with a start wait).
EXPECTED: JSON, what the module family renders: the ClickHouse section's members (clickhouse, external) and the two
password members as the family names them (passwordFile, databasePasswordFile)."""
import json
import pathlib
import sys

paths, expected = json.loads(sys.argv[1]), json.loads(sys.argv[2])
text = {name: pathlib.Path(path).read_text() for name, path in paths.items()}
rendered = {name: json.loads(content) for name, content in text.items()}
STORE = ('storage', 'clickhouse', 'database')


def rest(configuration):
    return {key: value for key, value in configuration.items() if key not in STORE}


alone = rendered['postgresql']
# PostgreSQL alone: neither `storage` nor a ClickHouse section, as before the options existed.
assert 'storage' not in alone and 'clickhouse' not in alone, sorted(alone)
assert alone['database']['passwordFile'] == expected['databasePasswordFile'], alone['database']['passwordFile']
assert alone['database']['jdbcUrl'].startswith('jdbc:postgresql://') and 'readinessUnit' not in alone['database']

# ClickHouse alone: the selection, the section with the server's members only, and nothing of PostgreSQL.
on_clickhouse = rendered['clickhouse']
assert on_clickhouse['storage'] == 'clickhouse'
assert on_clickhouse['clickhouse'] == {**expected['clickhouse'], 'passwordFile': expected['passwordFile']}, on_clickhouse['clickhouse']
assert 'database' not in on_clickhouse
for word in ('jdbc', 'postgres', 'database-password'):
    assert word not in text['clickhouse'].lower(), word

# Both sections: one file names both stores, and `storage` says which one serves.
for name, selected in (('clickhouseWithDatabase', 'clickhouse'), ('postgresqlWithClickhouse', 'postgresql')):
    both = rendered[name]
    assert both['storage'] == selected, (name, both['storage'])
    assert both['clickhouse'] == on_clickhouse['clickhouse'], name
    assert both['database'] == alone['database'], name

# A server without a password and with a start wait: no password member, and the wait as a number.
external = rendered['external']
assert external['storage'] == 'clickhouse' and external['clickhouse'] == expected['external'], external['clickhouse']
assert 'passwordFile' not in external['clickhouse'] and isinstance(external['clickhouse']['startWaitMs'], int)

# The store's selection changes the store's members and no other.
for name, configuration in rendered.items():
    assert rest(configuration) == rest(alone), name
    assert set(configuration) - set(alone) <= {'storage', 'clickhouse'}, (name, sorted(set(configuration) - set(alone)))
    # The section never holds a member the server's would refuse (the options' readinessUnit among them).
    assert set(configuration.get('clickhouse', {})) <= {'url', 'database', 'user', 'passwordFile', 'startWaitMs'}, name
print('rendered configurations: ' + ', '.join(sorted(rendered)))

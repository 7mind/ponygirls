#!/usr/bin/env python3
"""One-off correction of records that were stored with the type `fact` although their key says what they are.

Before the agents' text named the types of these records, its only complete example had `"type":"fact"`, and
records of GitHub accounting and of skill evidence were written with it. This script sets the type that the key
names, in the activity project only:

    github-issue-<digest>   -> github-issue
    github-pr-<digest>      -> github-pr
    skill-evidence-<slug>   -> skill-evidence

Usage: retype-fact-records.py [--apply]
Needs the `haystack` command on PATH, configured for the instance (as in an agent's shell). Without --apply it only
prints what it would change. With --apply each record is read, its top-level `type` member is replaced in the stored
JSON text (every other byte stays as it is: numbers are not re-encoded), and the result is written as the next
revision with a compare-and-swap on the revision read. A record that changed in between is reported and left alone;
nothing is retried. Records of other projects and records whose key names no type are not touched.
"""
import json
import subprocess
import sys

PREFIXES = (('github-issue-', 'github-issue'), ('github-pr-', 'github-pr'), ('skill-evidence-', 'skill-evidence'))
WRONG_TYPE = 'fact'
EXIT_USAGE = 2
EXIT_INCOMPLETE = 1


def haystack(*arguments, stdin=None):
    done = subprocess.run(['haystack', *arguments, '--json'], input=stdin, capture_output=True, text=True)
    if done.returncode != 0:
        return None, done.stderr.strip()
    return json.loads(done.stdout)['result'], None


def type_value_span(text):
    """(start, end) of the string token that is the value of the top-level member `type` of the JSON object `text`."""
    depth, index, key, expecting_value, spans = 0, 0, None, False, []
    while index < len(text):
        character = text[index]
        if character == '"':
            end = index + 1
            while text[end] != '"':
                end += 2 if text[end] == '\\' else 1
            token = text[index:end + 1]
            if depth == 1 and expecting_value:
                if key == 'type': spans.append((index, end + 1))
                expecting_value = False
            elif depth == 1:
                key = json.loads(token)
            index = end + 1
            continue
        if character in '{[': depth += 1
        elif character in '}]': depth -= 1
        elif character == ':' and depth == 1: expecting_value = True
        elif character == ',' and depth == 1: expecting_value, key = False, None
        elif depth == 1 and expecting_value and not character.isspace(): expecting_value = False  # a value that is no string
        index += 1
    if len(spans) != 1: raise ValueError(f'{len(spans)} top-level string members named type')
    return spans[0]


def exact(text):
    """The document with every number kept as its text, for comparing two documents without rounding."""
    return json.loads(text, parse_float=str, parse_int=str)


def retyped(text, new_type):
    start, end = type_value_span(text)
    changed = text[:start] + json.dumps(new_type) + text[end:]
    before, after = exact(text), exact(changed)
    if before['type'] != WRONG_TYPE or after != {**before, 'type': new_type}:
        raise ValueError('the rewrite would change more than the type')
    return changed


def main():
    arguments = sys.argv[1:]
    if arguments not in ([], ['--apply']):
        sys.stderr.write(__doc__)
        return EXIT_USAGE
    apply = arguments == ['--apply']
    identity, error = haystack('whoami')
    if identity is None:
        sys.stderr.write(f'whoami failed: {error}\n')
        return EXIT_INCOMPLETE
    project = identity['activityProjectId']
    found, error = haystack('search', f'archived:all type:{WRONG_TYPE}', '--project', project, '--all')
    if found is None:
        sys.stderr.write(f'search failed: {error}\n')
        return EXIT_INCOMPLETE
    plan = []
    for summary in found['items']:
        new_type = next((kind for prefix, kind in PREFIXES if summary['item'].startswith(prefix)), None)
        if new_type is None:
            print(f"left alone (the key names no type): {summary['key']}")
        else:
            plan.append((summary['key'], new_type))
    print(f"{len(plan)} records of project {project} to retype" + ('' if apply else ' (dry run; pass --apply to write)'))
    failures = 0
    for key, new_type in plan:
        if not apply:
            print(f'  {key}: {WRONG_TYPE} -> {new_type}')
            continue
        item, error = haystack('get', key)
        if item is None:
            failures += 1
            print(f'  {key}: read failed: {error}')
            continue
        try:
            document = retyped(item['document']['json'], new_type)
        except ValueError as problem:
            failures += 1
            print(f"  {key}: not rewritten at revision {item['revision']}: {problem}")
            continue
        written, error = haystack('put', key, '--file', '-', '--expected-revision', str(item['revision']), stdin=document)
        if written is None:
            failures += 1
            print(f"  {key}: write refused at revision {item['revision']}: {error}")
        else:
            print(f"  {key}: {WRONG_TYPE} -> {new_type}, revision {item['revision']} -> {written['revision']}")
    return EXIT_INCOMPLETE if failures else 0


if __name__ == '__main__':
    sys.exit(main())

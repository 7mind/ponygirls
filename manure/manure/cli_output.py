"""Human presentation of client-local results; never used by JSON or MCP."""
from __future__ import annotations

from dataclasses import dataclass
import struct
from typing import Literal, NotRequired, Protocol, TypedDict, cast


ColorMode = Literal['auto', 'always', 'never']
BOLD = '\x1b[1m'
HEADING = '\x1b[1;36m'
SUCCESS = '\x1b[1;32m'
ERROR = '\x1b[1;31m'
RESET = '\x1b[0m'


@dataclass(frozen=True)
class Presentation:
    colored: bool

    @classmethod
    def for_stream(cls, mode: ColorMode, as_json: bool, is_terminal: bool,
                   no_color: str | None, term: str | None) -> Presentation:
        return cls(not as_json and (mode == 'always' or
            (mode == 'auto' and is_terminal and not no_color and term != 'dumb')))

    def _paint(self, text: str, style: str) -> str:
        return style + text + RESET if self.colored else text

    def human(self, text: str) -> str:
        lines = []
        for line in text.split('\n'):
            if line.startswith('ID ') or line == 'Metadata search results (not file contents)':
                lines.append(self._paint(line, HEADING))
            elif line.startswith(('Uploaded artifact ', 'Fetched artifact ',
                                  'Deleted artifact ', 'Rotated password for artifact ',
                                  'Saved values of artifact ', 'Opened artifact ', 'Closed artifact ')):
                lines.append(self._paint(line, SUCCESS))
            else:
                label, separator, value = line.partition(': ')
                lines.append(self._paint(label + separator, BOLD) + value if separator
                             else self._paint(line, BOLD) if line.endswith(':') else line)
        return '\n'.join(lines)

    def help(self, text: str) -> str:
        lines = []
        for line in text.split('\n'):
            if line.startswith('usage: '):
                lines.append(self._paint('usage: ', HEADING) + line[len('usage: '):])
            else:
                lines.append(self._paint(line, HEADING) if line.endswith(':') else line)
        return '\n'.join(lines)

    def error(self, text: str) -> str:
        return self._paint(terminal_text(text), ERROR)


Access = Literal['internal', 'external', 'public']
SIZE_BASE = 1024
SIZE_UNITS = ('B', 'KiB', 'MiB', 'GiB', 'TiB', 'PiB', 'EiB')


class Identity(TypedDict):
    user_id: str
    type: str
    token_id: str


class Metadata(TypedDict):
    tags: list[str]
    hostname: str | None
    project_path: str | None


class Artifact(Metadata):
    artifact_id: str
    name: str
    visibility: Access
    state: str
    kind: Literal['file', 'dir']
    total_bytes: int
    file_count: int
    content_url: str
    created_by_user: str
    created_at: str
    expires_at: str | None


class Catalogue(TypedDict):
    artifacts: list[Artifact]
    next_cursor: str | None


class SearchEvidence(TypedDict):
    field: str
    path: str | None
    text: str
    score: float


class SearchHit(TypedDict):
    artifact: Artifact
    source_version: str
    generation_id: str
    policy_id: str
    embedding_profile: str | None
    embedding_space: str | None
    evidence: list[SearchEvidence]
    score: float


class SearchPage(TypedDict):
    hits: list[SearchHit]
    total: int
    count_scope: str
    ranking_limit: int | None
    next_cursor: str | None
    pending: int


class UploadReceipt(Metadata):
    artifact_id: str
    content_url: str
    access: Access
    expires_at: str | None
    external_password: NotRequired[str | None]
    password_note: NotRequired[str]
    editable: NotRequired[bool]


class StoredJson(Protocol):
    """A stored value: its JSON text (the client's `JsonText`)."""
    text: str


class Values(TypedDict):
    artifact_id: str
    editable: bool
    revision: int
    updated_at: str | None
    values: dict[str, StoredJson]


class EditRecord(TypedDict):
    revision: int
    created_at: str
    author: str | None
    set: dict[str, StoredJson]
    remove: list[str]


class EditHistory(TypedDict):
    edits: list[EditRecord]
    next_before: int | None


class FetchReceipt(TypedDict):
    artifact_id: str
    dest: str
    file_count: int
    total_bytes: int


class PasswordReceipt(TypedDict):
    external_password: str


def terminal_text(value: str) -> str:
    # Keep untrusted names/metadata inert, including C1 and bidi controls.
    return ''.join('\\\\' if char == '\\' else char if char.isprintable()
                   else char.encode('unicode_escape').decode('ascii') for char in value)


def compact_size(size: int) -> str:
    scaled = float(size)
    for unit in SIZE_UNITS:
        if scaled < SIZE_BASE or unit == SIZE_UNITS[-1]:
            return f'{size} B' if unit == 'B' else f'{scaled:.1f} {unit}'
        scaled /= SIZE_BASE
    raise AssertionError('size unit not selected')


def full_size(size: int) -> str:
    exact = f'{size} byte' + ('' if size == 1 else 's')
    return exact if size < SIZE_BASE else f'{compact_size(size)} ({exact})'


def access_label(access: Access) -> str:
    meanings = {'internal': 'authenticated readers only',
                'external': 'password required', 'public': 'anyone with the link'}
    return f'{access} ({meanings[access]})'


def metadata_lines(metadata: Metadata) -> list[str]:
    lines = ['Tags:'] if metadata['tags'] else ['Tags: none']
    lines += ['  - ' + terminal_text(tag) for tag in metadata['tags']]
    if metadata['hostname'] is not None:
        lines.append('Hostname: ' + terminal_text(metadata['hostname']))
    if metadata['project_path'] is not None:
        lines.append('Project: ' + terminal_text(metadata['project_path']))
    return lines


def identity(result: Identity) -> str:
    return '\n'.join(['User: ' + terminal_text(result['user_id']),
                      'Type: ' + terminal_text(result['type']),
                      'Token ID: ' + terminal_text(result['token_id'])])


def catalogue(result: Catalogue) -> str:
    return _catalogue(result, 'Pass --cursor with the same list options to continue.')


def _catalogue(result: Catalogue, continuation: str) -> str:
    artifacts = result['artifacts']
    if artifacts:
        rows = [('ID', 'ACCESS', 'STATE', 'SIZE', 'NAME')]
        rows += [(terminal_text(item['artifact_id']), terminal_text(item['visibility']),
                  terminal_text(item['state']), compact_size(item['total_bytes']),
                  terminal_text(item['name'])) for item in artifacts]
        widths = [max(len(row[column]) for row in rows) for column in range(len(rows[0]) - 1)]
        lines = ['  '.join(cell.rjust(widths[column]) if column == 3
                          else cell.ljust(widths[column]) if column < len(widths) else cell
                          for column, cell in enumerate(row)) for row in rows]
        lines += ['', f'{len(artifacts)} artifact' + ('' if len(artifacts) == 1 else 's')]
    else:
        lines = ['No artifacts found.']
    if result['next_cursor'] is not None:
        lines += ['', 'Next cursor: ' + terminal_text(result['next_cursor']),
                  continuation]
    return '\n'.join(lines)


def search(result: Catalogue | SearchPage, mode: str) -> str:
    if 'artifacts' in result:
        return 'Mode: ' + mode + '\n' + _catalogue(cast(Catalogue, result),
            'Pass --cursor with the same search expression and options to continue.')
    page = cast(SearchPage, result)
    lines = ['Mode: ' + mode, 'Metadata search results (not file contents)',
             f"Returned hits: {len(page['hits'])}",
             f"Count: {page['total']} (scope: {terminal_text(page['count_scope'])})"]
    if page['ranking_limit'] is not None:
        lines.append(f"Ranking limit: {page['ranking_limit']}")
    if not page['hits']:
        lines.append('No search hits.')
    for hit in page['hits']:
        lines += ['', artifact(hit['artifact']),
                  'Source version: ' + terminal_text(hit['source_version']),
                  'Generation: ' + terminal_text(hit['generation_id']),
                  'Policy: ' + terminal_text(hit['policy_id']),
                  'Embedding profile: ' + terminal_text(hit['embedding_profile'] if hit['embedding_profile'] is not None else 'none'),
                  'Embedding space: ' + terminal_text(hit['embedding_space'] if hit['embedding_space'] is not None else 'none'),
                  f"Score: {hit['score']}"]
        for evidence in hit['evidence']:
            lines += ['Evidence: ' + terminal_text(evidence['field']),
                      '  Path: ' + terminal_text(evidence['path'] if evidence['path'] is not None else 'none'),
                      '  Text: ' + terminal_text(evidence['text']),
                      f"  Score: {evidence['score']}"]
    if page['next_cursor'] is not None:
        lines += ['', 'Next cursor: ' + terminal_text(page['next_cursor'])]
    return '\n'.join(lines)


def artifact(result: Artifact) -> str:
    return '\n'.join([
        terminal_text(result['name']),
        'ID: ' + terminal_text(result['artifact_id']),
        'URL: ' + terminal_text(result['content_url'] or 'unavailable'),
        'Access: ' + access_label(result['visibility']),
        'State: ' + terminal_text(result['state']),
        'Kind: ' + ('directory' if result['kind'] == 'dir' else 'file'),
        'Size: ' + full_size(result['total_bytes']),
        f"Files: {result['file_count']}",
        'Created by: ' + terminal_text(result['created_by_user']),
        'Created: ' + terminal_text(result['created_at']),
        'Expires: ' + terminal_text(result['expires_at'] if result['expires_at'] is not None else 'never'),
        *metadata_lines(result),
    ])


def uploaded(result: UploadReceipt) -> str:
    lines = [
        'Uploaded artifact ' + terminal_text(result['artifact_id']),
        'URL: ' + terminal_text(result['content_url'] or 'unavailable'),
        'Access: ' + access_label(result['access']),
        'Expires: ' + terminal_text(result['expires_at'] if result['expires_at'] is not None else 'never'),
        *metadata_lines(result),
    ]
    if result.get('editable'):
        lines.append('Editable: yes (readers can save values; read them with: manure values '
                     + terminal_text(result['artifact_id']) + ')')
    if result['access'] == 'external':
        password = result['external_password']
        if password is not None:
            lines.append('External password: ' + terminal_text(password))
        else:
            lines += ['External password: not returned on resume',
                      'Password note: ' + terminal_text(result['password_note'])]
    return '\n'.join(lines)


def fetched(result: FetchReceipt) -> str:
    return '\n'.join(['Fetched artifact ' + terminal_text(result['artifact_id']),
                      'Destination: ' + terminal_text(result['dest']),
                      f"Files: {result['file_count']}",
                      'Size: ' + full_size(result['total_bytes'])])


def deleted(artifact_id: str) -> str:
    return 'Deleted artifact ' + terminal_text(artifact_id) + '.'


def password_rotated(artifact_id: str, result: PasswordReceipt) -> str:
    return '\n'.join(['Rotated password for artifact ' + terminal_text(artifact_id),
                      'External password: ' + terminal_text(result['external_password']),
                      'Previous password and grants have been revoked.'])


def value_text(value: StoredJson) -> str:
    """A stored value as one line of JSON of the same value, inert for a terminal: the stored text, in which a line
    break or tab between tokens is a space, and a character that is not printable is its `\\u` escape. JSON has such
    a character inside strings only, where the escape means the same; what the text escapes itself stays as it is."""
    def inert(char: str) -> str:
        if char in '\n\r\t':
            return ' '
        if char.isprintable():
            return char
        return ''.join(f'\\u{unit:04x}' for (unit,) in struct.iter_unpack('>H', char.encode('utf-16-be', 'surrogatepass')))
    return ''.join(inert(char) for char in value.text)


def _value_lines(result: Values) -> list[str]:
    lines = [f"Revision: {result['revision']}",
             'Last edit: ' + terminal_text(result['updated_at'] if result['updated_at'] is not None else 'never')]
    if not result['values']:
        return lines + ['Values: none']
    return lines + ['Values:'] + ['  ' + terminal_text(key) + ': ' + value_text(value)
                                 for key, value in result['values'].items()]


def values(result: Values) -> str:
    return '\n'.join(['Artifact: ' + terminal_text(result['artifact_id']),
                      'Editable: ' + ('yes' if result['editable'] else 'no'), *_value_lines(result)])


def values_saved(result: Values) -> str:
    return '\n'.join(['Saved values of artifact ' + terminal_text(result['artifact_id']), *_value_lines(result)])


def editable(result: Values) -> str:
    return '\n'.join([('Opened artifact ' if result['editable'] else 'Closed artifact ')
                      + terminal_text(result['artifact_id']) + ' for editing', *_value_lines(result)])


def edits(result: EditHistory) -> str:
    lines = [] if result['edits'] else ['No edits.']
    for edit in result['edits']:
        author = terminal_text(edit['author']) if edit['author'] is not None else 'a reader'
        lines.append(f"Revision {edit['revision']}: " + terminal_text(edit['created_at']) + ' by ' + author)
        lines += ['  set ' + terminal_text(key) + ': ' + value_text(value) for key, value in edit['set'].items()]
        lines += ['  removed ' + terminal_text(key) for key in edit['remove']]
    if result['next_before'] is not None:
        lines += ['', f"Older edits: pass --before {result['next_before']}"]
    return '\n'.join(lines)

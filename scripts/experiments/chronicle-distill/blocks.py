"""Pure Python block profile for the pilot and a three-logit serving bridge."""

from collections import Counter
from math import isfinite
import re

from evidence import CONTEXT, CONTINUE, NEW, KINDS, Unit, segments, tag_input, units
from extract import TOOL_ROLES, excerpt, notes
from score import require


OUTPUT_ROLES = TOOL_ROLES | {'reasoning', 'assistant'}
DENSE_LINES = 8
TAG_COUNT = 4
VIEW_CHARS = 384
MAX_FRAGMENT_BYTES = 2048


def block_units(source):
    """Coalesce only dense output fragments; retain all short and human-turn cuts."""
    lines = units(source)
    result = []
    start = 0
    for end, line in enumerate(lines, 1):
        if line.end[1] != 0:
            continue
        if line.role in OUTPUT_ROLES and end - start >= DENSE_LINES:
            text = source['fragments'][line.end[0] - 1]['text']
            result.append(Unit(line.role, text, line.end))
        else:
            result.extend(lines[start:end])
        start = end
    return result


def same_message(a, b):
    return (a['messageId'], a['messagePosition'], a['role']) == (b['messageId'], b['messagePosition'], b['role'])


def message_units(source):
    """Keep the source of a dense output message together, including its partial last fragment."""
    fragments = source['fragments']
    lines = units(source)
    result = []
    first = start = 0
    for end, line in enumerate(lines, 1):
        i, offset = line.end
        if offset or (i < len(fragments) and same_message(fragments[i-1], fragments[i])):
            continue
        # A long unbroken record has one unit per fragment despite having no real line cuts.
        one_line = i - first > 1 and all('\n' not in f['text'] for f in fragments[first:i])
        if line.role in OUTPUT_ROLES and (end-start >= DENSE_LINES or one_line):
            result.append(Unit(line.role, ''.join(f['text'] for f in fragments[first:i]), line.end))
        else:
            result.extend(lines[start:end])
        first, start = i, end
    return result


def compact_input(tok, source, items):
    """Only the tagger view is abbreviated. All offsets, notes and tags use the unabridged units."""
    view = [u._replace(text=excerpt(u.text, VIEW_CHARS))
            if u.role in OUTPUT_ROLES and (u.text.count('\n') >= DENSE_LINES-1
                                          or len(u.text.encode()) > MAX_FRAGMENT_BYTES) else u for u in items]
    return tag_input(tok, source, view, True)


def prepare(tok, source, slot_tokens):
    """The serving bridge passes its usable per-slot capacity after any backend reservation."""
    items = message_units(source)
    ids, positions = compact_input(tok, source, items)
    require(len(ids) <= slot_tokens, 'tagger slot exceeded')
    return items, ids, positions


def decode_blocks(source, items, logits, margin):
    """Penalize a new task only inside an open output message, never on a new message."""
    require(isfinite(margin) and margin >= 0, 'invalid transition margin')
    require(len(items) == len(logits), 'tag count mismatch')
    previous = source['previous']
    opened = previous is not None
    prior = previous['sourceTail'][-1] if opened and previous['sourceTail'] else None
    predictions = []
    i = 0
    for item, row in zip(items, logits, strict=True):
        require(len(row) == len(KINDS) and all(map(isfinite, row)), 'invalid class scores')
        fragment = source['fragments'][i]
        scores = list(row)
        interior = prior is not None and same_message(prior, fragment)
        if opened and item.role in OUTPUT_ROLES and interior:
            scores[NEW] -= margin
        label = max(range(3 if opened else 2), key=scores.__getitem__)
        # Whitespace alone cannot open a task or supply a nonblank evidence note.
        if not item.text.strip():
            attached = interior and opened and (not predictions or predictions[-1] != CONTEXT)
            label = CONTINUE if attached else CONTEXT
        predictions.append(label)
        opened |= label != CONTEXT
        i, offset = item.end
        prior = source['fragments'][i if offset else i-1]
    return predictions


_WORD = re.compile(r'(?<![\w-])[^\W\d_][\w-]{2,63}(?![\w-])')
_ROLE_STOP = frozenset(role.casefold() for role in OUTPUT_ROLES) | {'user', 'developer', 'system', 'prior'}
_COMMON = frozenset('the for from and that not this with was are have but has into after before will when our use while been only there'.split())


def keywords(note, available):
    # Prefer identifiers repeated in the goal and outcome. Never emit a role prefix as a tag.
    candidates = Counter(word for word in _WORD.findall(note.casefold())
                         if word not in _COMMON and word not in _ROLE_STOP
                         and all(term in available for term in word.split('-')))
    return [word for word, _ in candidates.most_common(TAG_COUNT)]


def grounded_parts(source, items, classes):
    """Build the compact annotation without a summary prompt, slot or model call."""
    parts = [[KINDS[label], *block[-1].end] for label, block in segments(items, classes)]
    if source['previous'] is not None:
        # Reusing a rendered update here would recursively quote the "prior:" field.
        previous = source['previous']
        source = dict(source, previous=dict(previous, updatedSummary=previous['initialSummary']))
    for index, note, available in notes(source, items, classes):
        require(note.strip(), 'empty evidence note')
        parts[index].extend([note, keywords(note, available)])
    return parts


def response(source, items, logits, margin):
    """Complete content object for ProblemPassageHttp, without a chat transport envelope."""
    classes = decode_blocks(source, items, logits, margin)
    result = []
    start = dict(fragmentIndex=0, scalarOffset=0)
    for kind, i, offset, *metadata in grounded_parts(source, items, classes):
        end = dict(fragmentIndex=i, scalarOffset=offset)
        part = dict(kind='Context' if kind == 'context' else 'Problem', start=start, end=end)
        if kind != 'context':
            summary, tags = metadata
            part.update(continuePrevious=kind == 'continue', summary=summary, tags=tags)
        result.append(part)
        start = end
    require(start == dict(fragmentIndex=len(source['fragments']), scalarOffset=0), 'incomplete coverage')
    return dict(parts=result)

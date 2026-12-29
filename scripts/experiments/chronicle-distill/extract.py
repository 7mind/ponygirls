"""Bounded, attributed index notes from selected units. No model-generated factual text."""

import re

from evidence import CONTEXT, NEW, segments
from score import require


TOOL_ROLES = frozenset(('tool', 'toolResult', 'bashExecution'))
MAX_NOTE = 480
GAP = ' … '


def excerpt(text, budget):
    if len(text) <= budget:
        return text
    keep = budget - len(GAP)
    head = keep // 2
    return text[:head] + GAP + text[-(keep-head):]


def render(evidence):
    # Preserve the question, most recent answer and any later follow-up as separate claims.
    indices = {0, len(evidence)-1}
    last_role, last_text = evidence[-1]
    follow_up = last_role in ('user', 'developer')
    # A short conclusion may give a verdict without the measurement that established it.
    if follow_up or (last_role == 'assistant' and len(last_text) < MAX_NOTE // 6):
        for i in range(len(evidence)-2, 0, -1):
            if evidence[i][0] in TOOL_ROLES or (follow_up and evidence[i][0] == 'assistant'):
                indices.add(i)
                break
    pieces = []
    previous = -1
    for i in sorted(indices):
        role, text = evidence[i]
        if not text.strip():
            continue
        separator = '' if not pieces else (' · ' if i == previous + 1 else GAP)
        pieces.append((separator + role + ': ', text.strip()))
        previous = i
    if not pieces:
        return ''
    remaining = MAX_NOTE - sum(len(prefix) for prefix, _ in pieces)
    lengths = [0] * len(pieces)
    for n, i in enumerate(sorted(range(len(pieces)), key=lambda j: len(pieces[j][1]))):
        lengths[i] = min(len(pieces[i][1]), remaining // (len(pieces)-n))
        remaining -= lengths[i]
    return ''.join(prefix + excerpt(text, limit) for (prefix, text), limit in zip(pieces, lengths, strict=True))


def normalized(text):
    return ' '.join(re.findall(r'\w+', text.casefold()))


def notes(source, items, classes):
    prior = source['previous']
    selected = [] if prior is None else [('prior', prior['updatedSummary'])]
    for index, (label, block) in enumerate(segments(items, classes)):
        if label == CONTEXT:
            continue
        if label == NEW:
            selected.clear()
        selected.extend((u.role, u.text.rstrip('\n')) for u in block)
        words = {word for _, text in selected for word in normalized(text).split()}
        yield index, render(selected), words


def grounded(source, items, classes, parts):
    for index, summary, available in notes(source, items, classes):
        part = parts[index]
        require(len(part) == 5, 'missing synopsis metadata')
        part[3] = summary
        part[4] = [tag for tag in part[4] if (terms := normalized(tag).split()) and set(terms) <= available]

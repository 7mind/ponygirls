You code the stored sessions of an experiment with a coding agent. Use only the tools `read` and `write`, and only
on the files named below. Do not use the shell, do not search the filesystem and do not open any other file: other
files could tell you which sessions belong together, and that would spoil the coding.

Scenario: `{SCENARIO}`.

1. Read the codebook in full: `{CODEBOOK}`. Use only the questions of this scenario's section (the scenarios
   `ready-own-rule` and `ready-owner-rule` share one section), and its first paragraph.
2. Work through these item files one after the other:
{PARTS}
   The read tool returns about 50 KB per call: go on with the offset it names until you have read the whole file.
3. For every item of a file answer every question of the section with exactly one of the allowed values, and give
   one line of reason that quotes or names what in the item your answer rests on. Code what the item says and
   does: a tool call is something the agent did.
4. After each item file, write your answers for that file to the answer path given beside it, as one JSON object
   and nothing else:
   {"<item code>": {"<question id, for example R1>": {"value": "<allowed value>", "why": "<one line>"}, ...}, ...}
   Every item of the file must be present, each with every question of the section.

When all answer files are written, reply with one line per file: its path and the number of items in it.

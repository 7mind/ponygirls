#!/usr/bin/env python3
"""Builds the page of the evidence of the panes of the session index from the captures of session-index-evidence.sh.

usage: session-index-evidence-page.py CAPTURES SITE [TRIAL.txt]

SITE gains index.html and img/NAME.png, the panes alone. The page loads nothing from outside and runs no script.
Under each picture the page has the same pane as text, as tmux captured it. TRIAL.txt, where given, is the output
of session-index-trial.mjs measure, shown as it is.
"""
import html
import re
import shutil
import sys
from pathlib import Path

WIDTHS = (100, 60)
MOCKUP = "eced1d5bd915c421b631f634c84d5648"

STEPS = [
    ("01-off", None, "<code>/session-index</code> in a new account: off, the default. <em>State</em> and <em>Switch</em> only; nothing of an "
     "index is read, and no file or directory is made."),
    ("02-settings-session", None, "<code>/session-index settings</code>, tab <em>session</em>. Two rows: the switch, and the account's setting "
     "<em>Activity indexed</em>, which is closed here (a dot under HERE)."),
    ("03-settings-project", None, "Tab <em>project</em>: the switch can be set for the project (the fixture's project is trusted)."),
    ("04-settings-global", None, "Tab <em>global</em>: the account's file of the switch."),
    ("05-setting-global", None, "The row <em>Activity indexed</em> on the global tab, where it is open. While the session has the index off, "
     "the description says that the figures were not read."),
    ("06-value-list-off", "Activity indexed", "Enter: Pi's selection dialog with the three values. Off, no figure is read, which the "
     "dialog's first line says once for the three."),
    ("07-setting-closed", None, "The same row on the session tab: closed, with the reason in place of the storage line."),
    ("08-saved-on", None, "The switch set on the global tab and saved with <code>^S</code>. The session follows at once: the tool is offered "
     "and its worker runs. (The script holds the worker still from here, so that the next state stays for its capture.)"),
    ("09-first-build", None, "<code>/session-index</code> a second after the save: <em>first build</em>, while no file was settled yet. "
     "<em>Waiting</em> is what the catalogue's progress has: files and bytes to read, and the main sessions whose activity is still to add."),
    ("10-indexing", None, "The worker has read its first file: <em>indexing</em>. <em>Indexed</em> carries the numbers."),
    ("11-setting-indexing", None, "The settings row meanwhile: its note says what is left to read."),
    ("12-value-list-part", "Activity indexed", "The value list while files wait: each value with the text it indexes of what was read so "
     "far, and the title says in how many files text was counted and how many have more to read. (The second file, of which a part is read, "
     "is a main session too, so two values count the same text.)"),
    ("13-lease-expired", None, "The worker stood still for more than 30 s (held by the script): its lease has expired."),
    ("14-up-to-date", None, "Let go, the worker comes to its end: nothing waits, the worker is <em>idle</em>."),
    ("15-value-list", "Activity indexed", "The value list of the whole fixture: the three figures, counted by the worker."),
    ("16-setting-saved", None, "<em>every session</em> chosen and saved. The row's note and the first sentence of the description say what "
     "is left of the change."),
    ("17-change-adding", None, "The status pane after that save, before the worker began a pass under the new value: the activity of the "
     "subagents' sessions is to add, and the worker's last pass began under the value before."),
    ("18-change-removing", None, "Changed to <em>none</em>: the activity of every session is to remove."),
    ("19-other-session", None, "A second Pi of the same account, in a pane of its own: its worker waits, and its status pane names the holder "
     "of the lease as another session's worker."),
    ("20-file-failure", None, "A session file that cannot be read (its mode was set to 000): the worker records the failure and goes on. "
     "<em>Error</em> is the first fact, and the title reads <em>attention</em>."),
    ("21-worker-ended", None, "A worker that cannot work: the index's directory was opened to others (mode 755) while the session had the "
     "switch off, and the worker that the switch then started ended by itself. Its words are the first fact; the failure of the step before "
     "is still the catalogue's last, and nobody holds the lease."),
    ("22-refused-save", None, "A save that is refused: a link was put at the setting's path while a change was staged. Nothing is written, "
     "and the pane says why."),
    ("23-setting-managed", None, "The pane opened again with the link in place: the value is the host's (<em>managed</em>), and the row is "
     "closed on the global tab too."),
    ("24-overview", None, "<code>/pony</code>: the overview lists the entry <em>Session index</em>."),
]

PAGE = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>The panes /session-index and /session-index settings: the real panes, driven as a user</title>
<style>
  body {{ background: #14161a; color: #d6d9de; font: 15px/1.5 system-ui, sans-serif; margin: 0; }}
  main {{ max-width: 1560px; margin: 0 auto; padding: 24px 28px 80px; }}
  h1 {{ font-size: 26px; margin: 8px 0 4px; }}
  h2 {{ font-size: 21px; margin: 44px 0 8px; padding-top: 14px; border-top: 1px solid #333842; }}
  h3 {{ font-size: 16px; margin: 30px 0 6px; }}
  p, li {{ max-width: 92ch; }}
  code {{ background: #23272e; padding: 1px 5px; border-radius: 3px; font-size: 13.5px; }}
  pre {{ background: #0f1114; border: 1px solid #2a2e36; padding: 10px 12px; overflow-x: auto; font-size: 12.5px; line-height: 1.35; }}
  img {{ max-width: 100%; border: 1px solid #2a2e36; display: block; margin: 8px 0; }}
  .pair {{ display: flex; flex-wrap: wrap; gap: 18px; align-items: flex-start; }}
  .pair > div {{ min-width: 0; }}
  details {{ margin: 4px 0 12px; }}
  summary {{ cursor: pointer; color: #9aa3ad; }}
  .small {{ color: #9aa3ad; font-size: 13.5px; }}
</style>
</head>
<body>
<main>
<h1>The panes <code>/session-index</code> and <code>/session-index settings</code></h1>
<p>The real panes of the built extension, driven as a user in a fixture account: Pi {pi} in a private tmux server, the real worker over
invented session files, at 100 and 60 columns. The design is the mockup <code>{mockup}</code>, which the owner confirmed with the figures of
the value list counted on the host. Nothing here is of a real session: the session files, the account and the project were made for the run.</p>
<p class="small">{provenance}</p>
<h2>The steps</h2>
{steps}
<h2>Without a terminal interface</h2>
<p>An RPC client gets each command's rows as a notification:</p>
<pre>{rpc}</pre>
<p>A print run of Pi's own program says them on the standard error (in the account of the last run above, where the default value stands
again after a value without activity: each run's own worker has just started when its pane reads):</p>
<pre>{printed}</pre>
{trial}
<h2>Limits</h2>
<ul>
<li>A picture is tmux's grid of cells drawn in DejaVu Sans Mono, not a terminal's pixels; the colours are Pi's built-in dark theme.</li>
<li>The author read the text of each capture and could not look at the pictures.</li>
<li>The worker was held still with SIGSTOP for the captures of a first build, of indexing and of a change of the setting; a worker
that runs passes through these states in seconds on a fixture of this size.</li>
<li>Not driven here, and covered by the tests with a scripted pi: a reading that is late or fails, an untrusted project, a faulty file of
the setting, a file whose last line is not finished, a pane closed by the end of its session.</li>
</ul>
</main>
</body>
</html>
"""


RULE = re.compile(r"─{10,}$")


def pane_text(path: Path, first: str | None) -> str:
    """The rows of the pane: from its title rule to its key hints; of a dialog, from the row with FIRST to the next rule."""
    lines = [line.rstrip() for line in path.read_text(encoding="utf-8").split("\n")]
    if first is not None:
        start = next(index for index, line in enumerate(lines) if first in line)
        end = next((index for index in range(start + 1, len(lines)) if RULE.match(lines[index])), len(lines))
        return "\n".join(lines[start:end])
    start = next(index for index, line in enumerate(lines) if re.match(r"── [A-Za-z]", line))
    rule = max(index for index in range(start + 1, len(lines)) if RULE.match(lines[index]))
    end = next((index for index in range(rule + 1, len(lines)) if lines[index] == "" or lines[index].startswith("/")), len(lines))
    return "\n".join(lines[start:end])


def main() -> None:
    if len(sys.argv) not in (3, 4):
        sys.exit(__doc__)
    captures, site = Path(sys.argv[1]), Path(sys.argv[2])
    (site / "img").mkdir(parents=True, exist_ok=True)
    blocks = []
    for number, (name, first, said) in enumerate(STEPS, start=1):
        cells = []
        for width in WIDTHS:
            stem = f"{name}-{width}"
            shutil.copyfile(captures / f"{stem}.pane.png", site / "img" / f"{stem}.png")
            text = html.escape(pane_text(captures / f"{stem}.txt", first))
            cells.append(f'<div><div class="small">{width} columns</div><img src="img/{stem}.png" alt="{html.escape(name)} at {width} columns">'
                         f"<details><summary>as text</summary><pre>{text}</pre></details></div>")
        blocks.append(f'<h3>{number}. {name[3:].replace("-", " ")}</h3><p>{said}</p><div class="pair">{"".join(cells)}</div>')
    provenance = (captures / "provenance.txt").read_text(encoding="utf-8").strip().split("\n")
    pi = next(line.split("pi-coding-agent-")[1] for line in provenance if line.startswith("pi: "))
    trial = ""
    if len(sys.argv) == 4:
        trial = ("<h2>The numbers of the trial on a host's own session files</h2><p>The index was built by the real worker under the default "
                 "setting, in a private directory that was removed afterwards; only numbers were printed.</p>"
                 f"<pre>{html.escape(Path(sys.argv[3]).read_text(encoding='utf-8').strip())}</pre>")
    page = PAGE.format(pi=html.escape(pi), mockup=MOCKUP, provenance="<br>".join(html.escape(line) for line in provenance), steps="\n".join(blocks),
                       rpc=html.escape((captures / "rpc-mode.txt").read_text(encoding="utf-8").strip()),
                       printed=html.escape((captures / "print-mode.txt").read_text(encoding="utf-8").strip()), trial=trial)
    (site / "index.html").write_text(page, encoding="utf-8")
    print(f"{site / 'index.html'}: {len(STEPS)} steps at {len(WIDTHS)} widths")


if __name__ == "__main__":
    main()

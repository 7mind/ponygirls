#!/usr/bin/env python3
"""Builds the page of the mockup of the fact of the search by meaning from the captures that capture.sh made.

usage: page.py CAPTURES SITE

SITE gains index.html and img/NAME.png, the panes alone. The page loads nothing from outside and runs no script.
Under each picture the page has the same pane as text, as tmux captured it.
"""
import html
import re
import shutil
import sys
from pathlib import Path

WIDTHS = (100, 60)
STATES = [
    ("1-none", "No embedding service is configured", "The commonest state today. One short fact, and nothing else: the search by meaning "
     "has no switch of its own and follows the account's search settings."),
    ("2-nothing", "A service is configured, nothing is embedded yet", "The worker indexes first, so a first build embeds nothing. The mode "
     "<code>hybrid</code> has nothing to rank with, and the fact says so."),
    ("3-embedding", "Embedding in progress on a large index", "How far it is, the model the index adopted, and the saved graph with what "
     "it does not hold yet. The Worker fact says <em>embedding</em>."),
    ("4-complete", "Complete and at rest", "Every passage has a vector and the graph holds them all."),
    ("5-failing", "The service fails", "The failure is an <em>Error</em> fact, first, in the form the pane has, and the title reads "
     "<em>attention</em>. The fact goes on saying what is embedded: the mode ranks that much."),
    ("6-again", "The service answers as another model than the one adopted", "Every vector is made anew under the model the service now "
     "answers as; until a graph is saved under it the mode has none."),
]

PAGE = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Mockup: the status pane /session-index with the fact of the search by meaning</title>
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
  .small {{ color: #9aa3ad; font-size: 13.5px; }}
</style>
</head>
<body>
<main>
<h1>Mockup: <code>/session-index</code> with the fact <em>Meaning</em></h1>
<p>A mockup to confirm; nothing of it is built. The session index is gaining a search by meaning (the mode <code>hybrid</code> of
<code>session_recall</code>). The status pane gains one fact, <em>Meaning</em>, after <em>Waiting</em>; the settings pane does not change.
The facts around the new one are drawn by the landed pane's own code over invented values; every number, name and time here is invented.</p>
<p class="small">{provenance}</p>
<h2>The six states</h2>
{states}
<h2>Open choices</h2>
<ol>
<li><b>The label.</b> Drawn: <em>Meaning</em>. The other: <em>Hybrid</em>, the name of the mode in the tool.</li>
<li><b>The count.</b> Drawn: the passages that have a vector, counted when the pane opens
(<code>211,400 of 339,004 passages embedded</code>); at this host's size that count costs the reading about 0.7 s of its 2 s. The other:
the worker's own last count with its age (<code>127,604 of 339,004 passages without a vector, counted 40s ago</code>), which costs nothing
and is what the tool's answers say.</li>
<li><b>The graph's size.</b> Drawn: not in the fact; <em>Index</em> carries the size of everything on disk. The other:
<code>graph of 208,896 vectors, 612 MiB, saved 40s ago</code>, which makes the fact three lines at 100 columns in its longest states.</li>
</ol>
<h2>Limits</h2>
<ul>
<li>A picture is tmux's grid of cells drawn in DejaVu Sans Mono, not a terminal's pixels; the colours are Pi's built-in dark theme.</li>
<li>The author read the text of each capture and could not look at the pictures.</li>
<li>The mockup shows how the fact reads, not that the function the pane will read gives each datum: the note names two that its brief
does not.</li>
</ul>
</main>
</body>
</html>
"""
RULE = re.compile(r"─{10,}$")


def pane_text(path: Path) -> str:
    lines = [line.rstrip() for line in path.read_text(encoding="utf-8").split("\n")]
    start = next(index for index, line in enumerate(lines) if re.match(r"── [A-Za-z]", line))
    rule = next(index for index in range(start + 1, len(lines)) if RULE.match(lines[index]))
    return "\n".join(lines[start:rule + 2])


def main() -> None:
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    captures, site = Path(sys.argv[1]), Path(sys.argv[2])
    (site / "img").mkdir(parents=True, exist_ok=True)
    blocks = []
    for name, title, said in STATES:
        cells = []
        for width in WIDTHS:
            stem = f"{name}-{width}"
            shutil.copyfile(captures / f"{stem}.pane.png", site / "img" / f"{stem}.png")
            cells.append(f'<div><div class="small">{width} columns</div><img src="img/{stem}.png" alt="{html.escape(title)} at {width} columns">'
                         f"<pre>{html.escape(pane_text(captures / f'{stem}.txt'))}</pre></div>")
        blocks.append(f'<h3>{name[0]}. {html.escape(title)}</h3><p>{said}</p><div class="pair">{"".join(cells)}</div>')
    provenance = "<br>".join(html.escape(line) for line in (captures / "provenance.txt").read_text(encoding="utf-8").strip().split("\n"))
    (site / "index.html").write_text(PAGE.format(provenance=provenance, states="\n".join(blocks)), encoding="utf-8")
    print(f"{site / 'index.html'}: {len(STATES)} states at {len(WIDTHS)} widths")


if __name__ == "__main__":
    main()

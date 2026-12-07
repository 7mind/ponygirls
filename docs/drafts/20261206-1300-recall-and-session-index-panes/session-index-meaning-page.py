#!/usr/bin/env python3
"""Builds the evidence page of the fact `Meaning` from the captures that session-index-meaning-evidence.sh made.

usage: session-index-meaning-page.py CAPTURES SITE

SITE gains index.html and img/NAME.png, each from the pane's title to the end of the screen. The page loads nothing from outside and runs no script.
Under each picture the page has the same pane as text, as tmux captured it.
"""
import html
import re
import shutil
import sys
from pathlib import Path

WIDTHS = (100, 60)
STEPS = [
    ("1-no-service", "No embedding service in the account's search settings",
     "The worker has indexed the fixture's session files. One short fact, and nothing else."),
    ("2-nothing-to-rank", "A service is configured and its requests for vectors are held",
     "The worker adopted the service's model and counted: no passage has a vector, and the mode <code>hybrid</code> has "
     "nothing to rank with. The fact names no model while no file of a graph is on disk: the engine tells the model "
     "only with a count of every vector, which a pane does not pay."),
    ("3-embedding", "Embedding in progress, held again after a graph was saved",
     "The passages are of now. The count beside them is the worker's last, with its age, made when it adopted the "
     "model: while it embeds the worker counts again at most once a minute. The saved graph and the vectors newer "
     "than it are of now. The script captures this step only where the pane says <em>not embedded</em>."),
    ("4-complete", "Complete",
     "The worker's record says complete. The graph on disk is the one the worker last saved. Of the vectors newer "
     "than it a question ranks up to 4,096 one by one and is made without the rest, until the worker saves again; the "
     "fact does not say how many those are."),
    ("5-failing", "The service answers 503 to a request for vectors",
     "A session file was written after the service began to fail. The failure is an <em>Error</em> fact, first, and the "
     "title reads <em>attention</em>. The record is not complete any more and its count is of before the new passage: "
     "the count's age says so."),
]

PAGE = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Evidence: the fact Meaning of the status pane /session-index</title>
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
<h1>Evidence: <code>/session-index</code> with the fact <em>Meaning</em>, as built</h1>
<p>The real status pane of the built extensions, driven in a fixture account in a private tmux server. The session
files are invented text. The worker is the extension's own; the embedding service is the scripted one of the
extension's tests on the loopback interface, which this run holds and makes fail. Each width is a run of its own
from a new account, so the numbers of the two widths differ where the worker was at another point.</p>
<p class="small">{provenance}</p>
<h2>The states</h2>
{steps}
<h2>The command's text outside the terminal interface</h2>
<p>A print run in the same account after step 4, while the session of the pane held the lease.</p>
<pre>{printed}</pre>
<h2>What a pane's reading costs on this fixture's index</h2>
<p>Twenty openings after step 4, by the trial's script of unit X4, with the search by meaning read and a saved
graph mapped. While no file of a graph is on disk the reading asks the engine for no count of vectors; where a
file is there and cannot be used, it counts every vector, which these figures do not show.</p>
<pre>{cost}</pre>
<h2>Limits</h2>
<ul>
<li>A picture is tmux's grid of cells drawn in DejaVu Sans Mono, not a terminal's pixels; the colours are Pi's
built-in dark theme. Each picture runs from the pane's title to the end of the screen, so it also holds Pi's
footer with the fixture's working directory, a temporary one under the runtime directory.</li>
<li>The author read the text of each capture and could not look at the pictures.</li>
<li>The fixture's index holds about 10,800 passages; the reading on the owner's index was not measured here.</li>
<li>The Worker fact with the word <em>embedding</em> is not in these captures: the worker renews its lease with
that word only between requests, and a held request is not between them. A test shows the word.</li>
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
    for name, title, said in STEPS:
        cells = []
        for width in WIDTHS:
            stem = f"{name}-{width}"
            shutil.copyfile(captures / f"{stem}.pane.png", site / "img" / f"{stem}.png")
            cells.append(f'<div><div class="small">{width} columns</div><img src="img/{stem}.png" alt="{html.escape(title)} at {width} columns">'
                         f"<pre>{html.escape(pane_text(captures / f'{stem}.txt'))}</pre></div>")
        blocks.append(f'<h3>{name[0]}. {html.escape(title)}</h3><p>{said}</p><div class="pair">{"".join(cells)}</div>')
    read = lambda name: html.escape((captures / name).read_text(encoding="utf-8").strip())
    provenance = "<br>".join(read("provenance.txt").split("\n"))
    (site / "index.html").write_text(PAGE.format(provenance=provenance, steps="\n".join(blocks), printed=read("print-mode.txt"), cost=read("cost.txt")), encoding="utf-8")
    print(f"{site / 'index.html'}: {len(STEPS)} steps at {len(WIDTHS)} widths")


if __name__ == "__main__":
    main()

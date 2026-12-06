#!/usr/bin/env python3
"""Builds the page of the evidence of the pane /recall from the captures that evidence.sh made.

usage: evidence-page.py CAPTURES SITE

SITE gains index.html and img/NAME.png, the panes alone. The page loads nothing from outside and runs no script.
Under each picture the page has the same pane as text, as tmux captured it.
"""
import html
import re
import shutil
import sys
from pathlib import Path

WIDTHS = (100, 60)
MOCKUP = "eced1d5bd915c421b631f634c84d5648"
EARLIER = "2b0df4d1d7f293be4f363fce82e6adf2"

STEPS = [
    ("01-before-sources", "<code>/recall</code> before any call, tab <em>Sources</em>. The Historian is off and the project's journal has no episode, so its "
     "extension has withdrawn its tool: the row says <em>hidden</em>, and under the table the reason stands in the words of the tool's answer. The "
     "account has no MCP server, so the three remote sources are <em>not installed</em>, with what that can mean. At 60 columns a source is a record."),
    ("01-before-stats", "Tab: <em>Stats</em>. Nothing called yet."),
    ("02-legend", "<code>?</code>: the legend. Its lines on when a source is offered come from the extension's list of sources."),
    ("03-withdrawn-sources", "The scripted model has called <code>recall</code> once. <em>Sources</em> is as before."),
    ("03-withdrawn-stats", "<em>Stats</em> after that call: the archive was asked and found nothing; the Historian was not asked, so it is in no "
     "counter, and LAST names what the call found of it."),
    ("04-reloaded-sources", "Another session of the project has committed an episode (written here with the Historian's own test fixture), and the "
     "session was reloaded: the Historian offers its tool, and both sources are available."),
    ("04-reloaded-stats", "<em>Stats</em> after the reload: the statistics live in memory and began again."),
    ("05-both-sources", "A call that reaches both sources. <em>Sources</em>."),
    ("05-both-stats", "<em>Stats</em>: the Historian answered, the archive found nothing."),
    ("06-failed-sources", "A source that fails: a hook of another extension refuses the nested call of the archive's tool. <em>Sources</em> is "
     "unchanged, since the tool is as callable as before."),
    ("06-failed-stats", "<em>Stats</em>: the archive failed last."),
    ("07-not-applicable-sources", "A query longer than the archive's tool takes. <em>Sources</em>."),
    ("07-not-applicable-stats", "<em>Stats</em>: the archive was not asked (N/A), the Historian was. At 60 columns the table keeps SOURCE, CALLS, OK, "
     "FAILED and LAST and names the five columns it hides, so N/A is among them."),
    ("08-overview", "<code>/pony</code>: the overview lists the pane as <em>Recall</em>."),
]

DIFFERENCES = [
    "<b>No column ACTIVE.</b> The statistics that the tool records are written when a call ends; nothing is recorded of a call in flight, and "
    "the pane shows only what is recorded. The layouts at 60 columns are the mockup's without it. They hold below 80 columns whatever the rows "
    "contain; from 80 columns a table gives up only the columns that do not fit.",
    "<b>A source can name two tools</b> (the remote ones: the tool that searches and the tool that reads a hit), and a call needs both. The "
    "Sources table has a line a tool, each with its own exposure; the mockup had one tool a source.",
    "<b>A line under the Sources table for every source that would not be called</b>, with the reason in the words of the tool's answer "
    "(step 1). The mockup had the reasons in the legend only, as fixed text. The pane asks the call's own code, which also gives the reason.",
    "<b>LAST can read <em>unavailable</em> or <em>not installed</em></b> (step 3). The tool records such a call as the last one of the source; "
    "the mockup's legend said that it is not counted. It is in no counter.",
    "<b>The legend</b> takes when each source is offered from the extension's list of sources, a line a source, and the bounds from the "
    "extension's own values; the mockup had one fixed sentence.",
    "<b>A fifth word for NOW, <em>unavailable</em></b>, for a tool that no tool can call for another reason than the three named (a tool "
    "declared to the model only). No source has such a tool; the tests cover it.",
    "<b>Five sources, not seven</b>: the extension's list has Haystack, the Historian, Chronicle, the context archive and Manure. The pane "
    "draws whatever the list holds. This account has no MCP server, so the three remote ones are not installed here; the tests draw them "
    "registered.",
    "<b>The line under an empty Stats table</b> reads <em>No call of recall has run in this session yet.</em> A call that the tool refuses for "
    "its arguments has not run and is recorded nowhere, so the mockup's words, that the model has not called it, could be untrue.",
    "<b>Keys</b>: <code>q</code> closes as Esc does, and a click on a tab shows it, as in the other read-only panes. The mockup's view had "
    "neither.",
    "<b>Not driven here</b>: a remote source that is installed (an MCP server), a source that runs into its bound (TIMEOUT), a tool that is "
    "registered and not active, a fault of the pane's own reading, and the pane closed by the end of its session. The tests cover them with a "
    "scripted pi.",
]

PAGE = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>The pane /recall: the real pane, driven as a user</title>
<style>
  body {{ background: #14161a; color: #d6d9de; font: 15px/1.5 system-ui, sans-serif; margin: 0; }}
  main {{ max-width: 1560px; margin: 0 auto; padding: 24px 28px 80px; }}
  h1 {{ font-size: 26px; margin: 8px 0 4px; }}
  h2 {{ font-size: 21px; margin: 44px 0 8px; padding-top: 14px; border-top: 1px solid #333842; }}
  p, li {{ max-width: 92ch; }}
  code {{ background: #23272e; padding: 1px 5px; border-radius: 3px; font-size: 13.5px; }}
  .limits {{ color: #a9afb8; font-size: 14px; }}
  .state {{ margin: 22px 0 34px; }}
  .caption {{ margin: 0 0 8px; }}
  .pair {{ display: flex; flex-wrap: wrap; gap: 14px; align-items: flex-start; }}
  figure {{ margin: 0; }}
  figure img {{ display: block; max-width: 100%; border: 1px solid #333842; }}
  figcaption {{ color: #8b929c; font-size: 12.5px; margin-top: 3px; }}
  details {{ margin-top: 6px; }}
  summary {{ color: #8b929c; font-size: 12.5px; cursor: pointer; }}
  pre {{ background: #0e1013; border: 1px solid #333842; padding: 8px 10px; font: 12.5px/1.3 "DejaVu Sans Mono", monospace; overflow-x: auto; margin: 4px 0 0; }}
</style>
</head>
<body>
<main>
<h1>The pane <code>/recall</code>: the real pane, driven as a user</h1>
<p>Evidence for the implementation of the pane <code>/recall</code> of the mockup <code>{mockup}</code>, which the owner confirmed. It replaces
the evidence <code>{earlier}</code>, made before the review: the pane now stands on the unit that added three remote sources. Repository
<code>ponygirls</code>, commit <code>{commit}</code>; extension <code>ponygirls-recall</code>.</p>
<ul>
<li>These are the real panes of Pi 1.8.0 with the extensions as the flake builds them from that commit. Pi lists the copies it loaded:
<code>{loaded}</code>.</li>
<li>The two sources are the real Historian and the real context archive of an account made for this and removed afterwards (an agent directory,
a home and a project under the runtime directory). The model is a scripted one on the loopback interface: a prompt <code>CALL recall {{…}}</code>
makes it call the tool. No request left the host, and no real account, session or journal was read.</li>
<li>Every count in the pictures is what the tool recorded of those calls. The journal's one episode and the hook that refuses a call are the
fixture's.</li>
<li>Each step is shown at 100 and at 60 columns; the two widths are two runs of the same journey, each in a new account. Under each picture is
the same pane as text.</li>
</ul>
<p class="limits">Limits. A picture is the grid of cells that {tmux} reports, drawn with DejaVu Sans Mono: not the pixels of a terminal, its
font or its handling of bold. The colours are those of Pi's built-in dark theme as Pi sent them; the owner's theme was not read, and the
background is the drawing script's assumption. The author cannot view images here: the text captures were read, and every step waited for the
text it must show before it was captured.</p>

<h2 id="journey">The journey</h2>
{steps}

<h2 id="text">Without a terminal interface</h2>
<p>The command gives the same facts as plain text, as <code>/pony</code> gives its overview. To an RPC client it is one notification. This is
what a new session of the same account said (the statistics are a session's, so they are empty):</p>
<pre>{rpc}</pre>
<p>In a print run pi delivers no notification, so the extension writes the text to the process output. Pi keeps the standard output of such a
run for the model's answer and puts this on the standard error: this is the standard error of <code>pi -p '/recall'</code> in the same
account, whose standard output was empty.</p>
<pre>{printed}</pre>

<h2 id="differences">Differences from the mockup</h2>
<ul>
{differences}
</ul>
</main>
</body>
</html>
"""


def pane_text(path: Path) -> str:
    """The rows of the pane in a plain capture: from its title rule to the row before Pi's editor border."""
    lines = path.read_text(encoding="utf-8").split("\n")
    first = next(index for index, line in enumerate(lines) if re.match(r"── [A-Za-z]", line))
    last = next((index for index in range(first + 1, len(lines)) if lines[index].startswith("──  ")), len(lines))
    return "\n".join(line.rstrip() for line in lines[first:last])


def main() -> None:
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    captures, site = Path(sys.argv[1]), Path(sys.argv[2])
    (site / "img").mkdir(parents=True)
    provenance = (captures / "provenance.txt").read_text(encoding="utf-8").splitlines()
    field = lambda name: next(line.split(": ", 1)[1] for line in provenance if line.startswith(f"{name}: "))
    loaded = [line for line in provenance if line.startswith("/nix/store/")]
    blocks = []
    for number, (name, caption) in enumerate(STEPS, start=1):
        cells = []
        for width in WIDTHS:
            shutil.copyfile(captures / f"{name}-{width}.pane.png", site / "img" / f"{name}-{width}.png")
            text = html.escape(pane_text(captures / f"{name}-{width}.txt"))
            cells.append(f'<figure><img src="img/{name}-{width}.png" alt="step {number}, {width} columns"><figcaption>{width} columns</figcaption>'
                         f"<details><summary>as text</summary><pre>{text}</pre></details></figure>")
        blocks.append(f'<div class="state"><p class="caption"><b>{number}.</b> {caption}</p><div class="pair">{"".join(cells)}</div></div>')
    page = PAGE.format(mockup=MOCKUP, earlier=EARLIER, commit=html.escape(field("commit")), tmux=html.escape(field("tmux")), loaded=html.escape(", ".join(loaded)),
                       steps="\n".join(blocks), rpc=html.escape((captures / "rpc-mode.txt").read_text(encoding="utf-8").rstrip()),
                       printed=html.escape((captures / "print-mode.txt").read_text(encoding="utf-8").rstrip()),
                       differences="\n".join(f"<li>{item}</li>" for item in DIFFERENCES))
    (site / "index.html").write_text(page, encoding="utf-8")
    print(f"{len(STEPS)} steps, {len(STEPS) * len(WIDTHS)} panes in {site}")


if __name__ == "__main__":
    main()

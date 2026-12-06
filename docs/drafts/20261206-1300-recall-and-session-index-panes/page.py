#!/usr/bin/env python3
"""Builds the page of the mockup from the captures that capture.sh made.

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

TODAY = [
    ("today-websearch-stats-fresh", "<code>/websearch</code>, tab <em>Web stats</em>, before any search. One row a source: its tier, counters, the last "
     "outcome, results, latency, deadline and cap. Zero is a dim dot; LAST is <em>never</em> until a search completes."),
    ("today-websearch-test-idle", "Tab <em>Test web</em>: an editor for a query. Enter runs the same service as the tool <code>web_search</code>; the "
     "search hub can do that because the service is its own code."),
    ("today-websearch-test-result", "After a test: the answer as the tool would give it."),
    ("today-websearch-stats-used", "<em>Web stats</em> after three tests (one answered by both sources, one that the main source failed, one empty). "
     "At 60 columns whole columns are dropped and named."),
    ("today-websearch-policy", "<code>?</code>: the policy and the legend of the tab."),
]
RECALL = [
    ("recall-sources-fresh", "<b>Tab <em>Sources</em>, a usual session.</b> For each source the tool that its adapter calls, what Pi says of that tool "
     "now, and what follows from it. Here the Historian and Blabber have withdrawn their tools (<em>hidden</em>), and the session index is not "
     "installed. At 60 columns each source is a record, as the web search pane does below its narrowest table."),
    ("recall-stats-fresh", "<b>Tab <em>Stats</em>, nothing called yet.</b> The counters are those of this session, kept in memory."),
    ("recall-stats-used", "<b><em>Stats</em> after some calls.</b> Chronicle failed last; Manure ran into its bound once; the archive was not searched "
     "twice because it cannot apply a date (<em>N/A</em>)."),
    ("recall-sources-none", "<b>No source installed.</b> The recall extension is loaded and no tool of a source is registered."),
    ("recall-stats-none", "<b><em>Stats</em> with no source installed.</b>"),
    ("recall-sources-full", "<b>Every source installed and available.</b>"),
    ("recall-stats-full", "<b>A full table</b>: every counter in use, one call in flight. At 60 columns LATENCY, WHEN, N/A, EMPTY and TIMEOUT are "
     "dropped and named; SOURCE, ACTIVE, CALLS, OK, FAILED and LAST stay."),
    ("recall-legend", "<b><code>?</code>: the legend.</b> It also says that the pane has no test, and why."),
]
STATUS = [
    ("index-status-off", "<b>Off, the default.</b> Off means no tool, no worker and no read of the index (proposal 4.7), so the pane shows the "
     "switch and nothing of the index."),
    ("index-status-building", "<b>On, the first build.</b> This process holds the worker's lease and indexes."),
    ("index-status-current", "<b>On and up to date.</b>"),
    ("index-status-other-lease", "<b>Another Pi process holds the lease.</b> This session only asks; the facts are read from the index's catalogue."),
    ("index-status-removing", "<b>The setting was changed towards less, and the worker is removing.</b>"),
    ("index-status-failed", "<b>A failure.</b> As in the Historian's pane, an error is the first fact and the title asks for attention."),
    ("index-status-with-meaning", "<b>Not proposed: the second stage as a greyed fact.</b> The proposal is to show nothing of search by meaning until "
     "it is built (question 7)."),
]
SETTINGS = [
    ("index-settings-off", "<b><code>/session-index settings</code> as it opens, off.</b> The switch has the three scopes, as the Historian's."),
    ("index-settings-activity-session", "<b>The second row on the tab <em>session</em>.</b> What is indexed is the account's alone: the row is closed "
     "here, with the closed row that the hybrid switch introduced."),
    ("index-settings-on", "<b>On for the account.</b>"),
    ("index-settings-activity-global", "<b>The second row on the tab <em>global</em>.</b> The description says what each value costs on this host."),
    ("index-settings-activity-editor", "<b>Enter: the editor.</b> Pi's own selection dialog, as the Cuckoo settings use it for a value of a few choices."),
    ("index-settings-activity-staged", "<b>A value chosen.</b> Staged, not saved."),
    ("index-settings-activity-saved", "<b>After <code>^S</code>.</b> The worker begins to index what the new value adds; the row's note says how much "
     "is left, and the description begins with it."),
    ("index-settings-removing", "<b>A change towards less, under way.</b>"),
]
EDITOR = "index-settings-activity-editor"

LEGEND = [
    ("<code>/recall</code>, <em>Sources</em>: SOURCE, TOOL", "The adapters of the recall extension: a fixed list.", "display"),
    ("<em>Sources</em>: EXPOSURE, NOW", "<code>pi.getAllTools()</code> (is the tool registered, and its exposure) and <code>pi.getActiveTools()</code>, "
     "read when the pane opens. No tool is called.", "display"),
    ("<em>Stats</em>: the counters, LAST, WHEN, LATENCY", "Counted by the tool <code>recall</code> as its calls end, in memory, reset on reload; no query, "
     "hit or error text. The web search pane's monitor is the precedent.", "new: a monitor in the recall extension"),
    ("The legend's reasons for <em>hidden</em>", "Fixed text an adapter: Pi gives no reason for a withdrawn tool.", "display"),
    ("<code>/session-index settings</code>: <em>Session index</em>", "The shared switch with three scopes.", "new: the setting (unit X3)"),
    ("<em>Activity indexed</em>", "A setting of the account in a file of the agent directory; closed on the other tabs; edited with Pi's selection "
     "dialog.", "new: the setting and its store; the row's parts exist"),
    ("Its note <em>removing: … left</em> / <em>indexing: … left</em>", "The worker's progress, read from the index's catalogue when the pane opens.",
     "display; the catalogue has to hold the progress"),
    ("<code>/session-index</code>: <em>Indexes</em>, <em>Indexed</em>, <em>Waiting</em>", "Counts of the catalogue, read when the pane opens.",
     "display; the catalogue has to hold them"),
    ("<em>Worker</em>", "The lease's row: its holder (this process or another, by its process id), when it was renewed, what the worker does.",
     "display; the lease has to say what the worker does"),
    ("<em>Error</em>", "The worker's last failure with its time.", "display; the catalogue has to keep it"),
    ("<em>Index</em>", "The directory and its size on disk.", "new: a size read when the pane opens"),
]

PAGE = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>The panes /recall and /session-index: a mockup</title>
<style>
  body {{ background: #14161a; color: #d6d9de; font: 15px/1.5 system-ui, sans-serif; margin: 0; }}
  main {{ max-width: 1560px; margin: 0 auto; padding: 24px 28px 80px; }}
  h1 {{ font-size: 26px; margin: 8px 0 4px; }}
  h2 {{ font-size: 21px; margin: 44px 0 8px; padding-top: 14px; border-top: 1px solid #333842; }}
  h3 {{ font-size: 17px; margin: 28px 0 6px; }}
  p, li {{ max-width: 92ch; }}
  code {{ background: #23272e; padding: 1px 5px; border-radius: 3px; font-size: 13.5px; }}
  .ask {{ background: #1d2a22; border: 1px solid #3c6b4c; padding: 12px 16px; border-radius: 6px; max-width: 92ch; }}
  .limits {{ color: #a9afb8; font-size: 14px; }}
  .state {{ margin: 22px 0 30px; }}
  .caption {{ margin: 0 0 8px; }}
  .pair {{ display: flex; flex-wrap: wrap; gap: 14px; align-items: flex-start; }}
  figure {{ margin: 0; }}
  figure img {{ display: block; max-width: 100%; border: 1px solid #333842; }}
  figcaption {{ color: #8b929c; font-size: 12.5px; margin-top: 3px; }}
  details {{ margin-top: 6px; }}
  summary {{ color: #8b929c; font-size: 12.5px; cursor: pointer; }}
  pre {{ background: #0e1013; border: 1px solid #333842; padding: 8px 10px; font: 12.5px/1.3 "DejaVu Sans Mono", monospace; overflow-x: auto; margin: 4px 0 0; }}
  table {{ border-collapse: collapse; margin: 10px 0 18px; }}
  th, td {{ border: 1px solid #333842; padding: 6px 10px; vertical-align: top; text-align: left; }}
  th {{ background: #1c2026; }}
  .new {{ color: #e0b050; }}
  .show {{ color: #7fc79b; }}
  nav a {{ color: #8fb8e8; margin-right: 14px; }}
</style>
</head>
<body>
<main>
<h1>The panes <code>/recall</code> and <code>/session-index</code>: a mockup</h1>
<p>For the owner to confirm before either pane is built. Repository <code>ponygirls</code>, commit <code>{commit}</code>. The tool
<code>recall</code> and the session index are being built from the proposal of 6 December; their panes come after, and only as confirmed here.</p>
<p class="ask"><b>Asked of the owner:</b> confirm the two panes, or say what to change, and answer the questions at the end by their numbers.
Nothing of an extension is changed until then.</p>
<nav><a href="#today">The web search pane today</a><a href="#test">Can a pane run a test?</a><a href="#recall">Proposed: /recall</a>
<a href="#status">Proposed: /session-index</a><a href="#settings">Proposed: its settings</a><a href="#legend">Legend</a><a href="#questions">Questions</a></nav>

<h3>What the pictures are</h3>
<ul>
<li><b>Today</b>: the real pane <code>/websearch</code> of Pi 1.8.0 with the search hub built from the commit above. Its two sources are a scripted
search service on the loopback interface, so the results are invented and no request left the host.</li>
<li><b>Proposed</b>: the same Pi drawing the proposed panes through the components the real panes use. A mock extension gives fixed values to the
real settings pane and controller and to the real facts pane. The pane <code>/recall</code> is a view of the mockup's own, made of the shared
parts that the web search pane is made of, with that pane's rules for a table. No index, session, settings file or tool is read or called.</li>
<li>Everything ran in an account made for it and removed afterwards: an agent directory, a home and a project under the runtime directory, and a
scripted model that was never asked anything. The paths that begin with <code>/run/user/</code> are that account's. Every count, size, time
and process id in the proposed panes is invented; the sizes follow the proposal's census of this host.</li>
<li>Each state is shown at 100 and at 60 columns, with the same pane as text under each picture.</li>
</ul>
<p class="limits">Limits. A picture is the grid of cells that {tmux} reports, drawn with DejaVu Sans Mono: not the pixels of a terminal, its
font or its handling of bold. The colours are those of Pi's built-in dark theme as Pi sent them; the owner's theme was not read, and the
background is the drawing script's assumption. The author cannot view images here: the text captures were read. The mockup proves how the
panes look, not that anything works: no source is called and no index exists.</p>

<h2 id="today">1. The precedent: the web search pane today</h2>
{today}

<h2 id="test">2. Can a pane run a test of <code>recall</code>?</h2>
<p><b>Not with what Pi gives a pane.</b> Read in Pi 1.8.0 (<code>docs/extensions.md</code>, <code>dist/core/extensions/types.d.ts</code>) and
tried in a spike:</p>
<ul>
<li><code>ctx.executeTool()</code> and <code>ctx.tools</code> exist only on <code>ExtensionToolContext</code>, the context of a tool's
<code>execute()</code>. The context of a command (<code>ExtensionCommandContext</code>) has neither, and <code>ExtensionAPI</code> (<code>pi</code>)
has no way to run a tool. Seen: both are <code>undefined</code> in a command.</li>
<li><code>pi.getAllTools()</code> gives each tool's <code>name</code>, <code>description</code>, <code>parameters</code>, <code>exposure</code>,
<code>sourceInfo</code> and hints, and no <code>execute</code>. So a pane can show whether each source's tool is registered and how it is exposed,
and with <code>pi.getActiveTools()</code> whether a direct one is active; it cannot call one. Seen: the Historian's withdrawn tool reads
<code>hidden</code>, the archive's <code>direct</code>.</li>
<li>The web search pane can test because the search is the search hub's own code. The sources of <code>recall</code> are other extensions' tools
and MCP servers' tools: <code>recall</code> has no client of its own, by design.</li>
<li><b>What would work, and is not proposed</b>: (b) a key that hands a query to the model with <code>pi.sendUserMessage()</code>: a turn of
inference, written into the transcript. (c) A tool context kept from the model's last call of <code>recall</code>: in the spike a kept context
ran a tool from a command after its call had ended. Nothing documents that; it needs the model to have called the tool once in the session;
the nested call repeated the id of an earlier one. (d) A change of Pi that gives a command <code>executeTool</code>: this repository already
carries patches of Pi.</li>
</ul>
<p>So the proposed pane has no test tab, and its legend says so. Question 1 offers the alternatives.</p>

<h2 id="recall">3. Proposed: the pane <code>/recall</code></h2>
<p>Two tabs, as the web search pane has several: <em>Sources</em> says what <code>recall</code> would search now; <em>Stats</em> says what its
calls came to in this session. The words of the counters are the web search pane's. Nothing is selected or changed in this pane.</p>
{recall}

<h2 id="status">4. Proposed: the status pane <code>/session-index</code></h2>
<p>A facts pane, as <code>/historian</code> and <code>/context-archive</code> are: the state first, then what is indexed of what is there, then
the worker.</p>
{status}

<h2 id="settings">5. Proposed: <code>/session-index settings</code></h2>
<p>The shared settings pane with two rows. The proposal's three values of what is indexed differ only in whose activity is indexed (the
conversation of every session always is), and the pane's HERE column holds sixteen characters: so the row is <em>Activity indexed</em> with the
values <em>main sessions</em> (the default), <em>every session</em> and <em>none</em>.</p>
{settings}

<h2 id="legend">6. Legend: what each part is, and what is new</h2>
<table>
<tr><th>Part</th><th>Where it comes from</th><th>Kind</th></tr>
{legend}
</table>

<h2 id="questions">7. Questions for the owner</h2>
<ol>
<li><b>A test in <code>/recall</code>.</b> (a, proposed) None; the legend says why. (b) A key that asks the model to call <code>recall</code> with a
query: one turn of inference, in the transcript. (c) A test through a tool context kept from the model's last call: undocumented, and only
after such a call. (d) A patch of Pi that lets a command run a tool.</li>
<li><b>One table or two tabs.</b> (a, proposed) <em>Sources</em> and <em>Stats</em>. (b) One table: at 100 columns it would have to drop the
tool's name or the counters.</li>
<li><b>Words of <code>/recall</code>.</b> The counters OK, EMPTY, FAILED, TIMEOUT as the web search pane, with CALLS and N/A; NOW as
<em>available</em>, <em>hidden</em>, <em>inactive</em>, <em>not installed</em>. Proposed: as shown.</li>
<li><b>A count of hits</b> (a column RESULTS, last and total, as the web search pane has). Proposed: no; the proposal keeps no result, and a
count was not asked for.</li>
<li><b>The setting of what is indexed.</b> The row <em>Activity indexed</em> with <em>main sessions</em>, <em>every session</em>,
<em>none</em>. Proposed: as shown.</li>
<li><b>The costs in that row's description.</b> (a, proposed) The figures of this host from the proposal, as fixed text under "On this host".
They age, and are wrong on another host. (b) Figures that the worker works out from the session files: new mechanism, since it would have to
measure text that it does not index. (c) No figures.</li>
<li><b>Search by meaning, which is not built.</b> (a, proposed) Nothing in either pane until the second stage lands. (b) A greyed fact, as
pictured.</li>
<li><b>The status pane while the extension is off.</b> (a, proposed) It reads nothing and shows the switch, as "off: no read of the index"
says. (b) It reads the catalogue and shows the index that other sessions keep.</li>
<li><b>Units.</b> Indexed: sessions and the text indexed. Waiting: sessions and the size of their files, since the text of a file is not known
before it is read. Proposed: as shown.</li>
</ol>
</main>
</body>
</html>
"""


def pane_text(path: Path, dialog: bool) -> str:
    """The rows of the pane in a plain capture; for a dialog of Pi's own, the rows from its title to the next rule."""
    lines = path.read_text(encoding="utf-8").split("\n")
    if dialog:
        first = next(index for index, line in enumerate(lines) if line.startswith(" Activity indexed"))
        last = next(index for index in range(first + 1, len(lines)) if lines[index].startswith("──"))
    else:
        first = next(index for index, line in enumerate(lines) if re.match(r"── [A-Za-z]", line))
        last = next((index for index in range(first + 1, len(lines)) if lines[index].startswith("──  ")), len(lines))
    return "\n".join(line.rstrip() for line in lines[first:last])


def section(captures: Path, site: Path, states: list[tuple[str, str]]) -> str:
    blocks = []
    for name, caption in states:
        cells = []
        for width in WIDTHS:
            shutil.copyfile(captures / f"{name}-{width}.pane.png", site / "img" / f"{name}-{width}.png")
            text = html.escape(pane_text(captures / f"{name}-{width}.txt", name == EDITOR))
            cells.append(f'<figure><img src="img/{name}-{width}.png" alt="{name}, {width} columns"><figcaption>{width} columns</figcaption>'
                         f"<details><summary>as text</summary><pre>{text}</pre></details></figure>")
        blocks.append(f'<div class="state"><p class="caption">{caption}</p><div class="pair">{"".join(cells)}</div></div>')
    return "\n".join(blocks)


def main() -> None:
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    captures, site = Path(sys.argv[1]), Path(sys.argv[2])
    (site / "img").mkdir(parents=True)
    provenance = (captures / "provenance.txt").read_text(encoding="utf-8").splitlines()
    field = lambda name: next(line.split(": ", 1)[1] for line in provenance if line.startswith(f"{name}: "))
    legend = "\n".join(f'<tr><td>{part}</td><td>{source}</td><td class="{"new" if kind.startswith("new") else "show"}">{kind}</td></tr>' for part, source, kind in LEGEND)
    page = PAGE.format(commit=html.escape(field("commit")), tmux=html.escape(field("tmux")), today=section(captures, site, TODAY),
                       recall=section(captures, site, RECALL), status=section(captures, site, STATUS), settings=section(captures, site, SETTINGS), legend=legend)
    (site / "index.html").write_text(page, encoding="utf-8")
    print(f"{len(list((site / 'img').iterdir()))} panes in {site}")


if __name__ == "__main__":
    main()

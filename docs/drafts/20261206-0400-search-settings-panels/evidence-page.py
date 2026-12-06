#!/usr/bin/env python3
"""Builds the page of the evidence from the captures that evidence.sh made.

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
MOCKUP = "1daf0d5ad124e0d49cd3f7471a7b35c7"
EARLIER = "9c08b6266eef73ba338297a741e925e4"

# (name of the capture, what was done and what the pane must show, the entry of files.txt that belongs to it or None)
STEPS = [
    ("01-settings-session", "<code>/context-archive settings</code>, as it opens (tab <em>session</em>), the new row selected. "
     "The row is closed here: a dot under HERE, no key that changes it, and where to set it.", "before"),
    ("02-settings-global-off", "Tab, Tab: the tab <em>global</em>. No switch file: <em>inherit</em>, and <code>space</code> is offered.", None),
    ("03-staged-on", "Space: staged, nothing written yet.", None),
    ("04-saved-on", "<code>^S</code>: saved. The file is the switch, and the extension's reader says <em>on</em>. The session that runs "
     "started without the mode, and the row says so.", "on saved"),
    ("05-status-saved-on", "Esc, then <code>/context-archive</code>: the status pane reads the switch again and says the same.", None),
    ("06-settings-on", "<code>/reload</code>, then the settings pane: the session started with the switch. No note; <code>r</code> is offered.", None),
    ("07-status-on", "The status pane after <code>/reload</code>: on. Nothing is archived in this session, so nothing was embedded or sent.", None),
    ("08-historian-status", "<code>/historian</code> in the same session: the last fact, <em>Hybrid</em>, with the host of the service that "
     "this session read at its start.", None),
    ("09-saved-off", "Settings, Space, <code>^S</code>: switched off. The file stays and says off; the reader says <em>off</em>, not faulty. "
     "The session keeps the mode until it starts again.", "off saved"),
    ("10-status-saved-off", "The status pane then: on in this session, off after <code>/reload</code>.", None),
    ("11-staged-inherit", "Settings, <code>r</code>: inheritance staged.", None),
    ("12-saved-inherit", "<code>^S</code>: the file is gone.", "inherit saved"),
    ("13-link-save-refused", "Space stages <em>on</em> again; then a symbolic link is put at the path from outside, as Home Manager would, and "
     "<code>^S</code> is pressed. The save is refused with the reason. The link, its target and the target's directory are unchanged. The row "
     "shows the link's value as <em>managed</em> at once; the staged change is kept, unused (<code>· •</code>), until Esc discards it.",
     "after the refused save"),
    ("14-link-managed", "Esc, and the settings pane opened again: the link's value is shown as <em>managed</em>, the row is closed on this "
     "tab too.", None),
    ("15-link-keys-do-nothing", "Space, <code>r</code> and <code>^S</code> on that row: nothing is staged, nothing is saved.",
     "after space, r and ^S on the managed row"),
    ("16-status-managed", "The status pane with the link: on (the session of step 6 is still running), set by the host's configuration.", None),
    ("17-faulty", "The link is removed and a file that is no switch is written by hand (<code>on</code>). The settings pane: the note, which "
     "also says that this session keeps the mode, and, first in the description, the reader's reason.", "a faulty file written by hand"),
    ("18-status-faulty-session-on", "The status pane in the session that still has the mode on: what the session does, then what the file is.", None),
    ("19-status-faulty", "<code>/reload</code>, then the status pane: the mode is off, with the reason.", None),
    ("20-faulty-session-off", "The settings pane in that session.", None),
    ("21-faulty-replaced", "Space, <code>^S</code>: a value saved over the faulty file replaces it.", "on saved over the faulty file"),
    ("22-settings-no-service", "<code>search-defaults.json</code> is removed and the session reloaded: the switch is on and no embedding "
     "service is configured.", None),
    ("23-status-no-service", "The status pane then.", None),
    ("24-historian-no-service", "<code>/historian</code> then: the mode does not exist.", None),
]

DIFFERENCES = [
    "<b>The fact <em>Embedding</em> and the row's description speak of the settings file</b>, where the mockup had the bare host and "
    "<q>sent to the embedding service (host)</q>. The pane reads <code>search-defaults.json</code> when it opens; a running session read it "
    "earlier, once, and may hold another reading. So the fact reads <code>search-defaults.json names …</code>, and the description "
    "<q>They name … now</q> (steps 1 to 23). In a session that has read the file already the fact ends with <q>this session keeps its earlier "
    "reading until /reload</q>, and a failed request is called this session's; no step here has such a session. Asked for by the review.",
    "<b>The row's note can hold two parts</b>, joined with a dot, where the switch needs something and the session also differs from it "
    "(step 17: <q>switch file faulty · this session keeps it until /reload</q>). The mockup had one note a state. Asked for by the review.",
    "<b>The dot of a closed row</b> is drawn in the pane's <em>muted</em> colour while its row is selected (steps 1, 14). The mockup drew it "
    "<em>dim</em> always. The shared pane uses <em>muted</em> on the selection band for everything that recedes, because <em>dim</em> is "
    "unreadable there; a closed row that is not selected keeps <em>dim</em> (by the pane's code; no step shows one).",
    "<b>Step 13 was not in the mockup</b>: a link that appears while a change is staged. The pane shows the refusal and the link's value, and "
    "keeps the draft without using it, so the row reads <code>· •</code> with <code>^S save</code> still offered; a second save is refused "
    "again. Esc discards the draft.",
    "<b>Step 18 differs from the mockup's faulty state</b>, which was drawn for a session without the mode. In a session that has the mode on, "
    "the fact says what the session does and then that the file is faulty. Step 19 is the mockup's state.",
    "<b>Steps 10, 16 and 18 read <q>the embedding has not begun in this session</q></b> where the mockup's pictures of the same states showed "
    "counts: this account has no archive, so the session has embedded nothing. The counts are covered by the tests, not here.",
    "<b>Not driven here, and so not compared</b>: the states that need a session that embeds or a service that answers (counts, a failed "
    "request, a hold, a failure of the semantic half), refused search settings, a managed switch that says off, and the Historian's facts after "
    "a find or a failed index. The tests cover them. For refused search settings the fact's words are doubled (<q>settings refused · the search "
    "settings are refused: …</q>), because the engine's reader words its reason that way.",
    "<b>A managed switch that says off</b> reads <code>off · set by the host's configuration</code> in the status pane, without the hint that "
    "the settings pane switches it on. The mockup had no picture of it.",
]

PAGE = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Search settings in the panes: the real panes, driven as a user</title>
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
  .file {{ margin: 0 0 8px; color: #7fc79b; font-size: 14px; }}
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
<h1>Search settings in the panes: the real panes, driven as a user</h1>
<p>Evidence for the implementation of the mockup <code>{mockup}</code>, which the owner confirmed. It replaces the artifact
<code>{earlier}</code>, made before the corrections of the review. Repository <code>ponygirls</code>, commit <code>{commit}</code>; extensions <code>ponygirls-context-archive</code> and <code>ponygirls-historian</code>.</p>
<ul>
<li>These are the real panes of Pi 1.8.0 with the two extensions as the flake builds them from that commit. Pi lists the copies it loaded:
<code>{loaded}</code>.</li>
<li>Everything ran in an account made for it and removed afterwards: an agent directory, a home and a project under the runtime directory, and
a scripted model on the loopback interface, which was never asked anything. The paths that begin with <code>/run/user/</code> are that
account's; its agent directory is its <code>~/.pi/agent</code>.</li>
<li>The fixture's <code>search-defaults.json</code> names a service on <code>embed.example.net</code>, a host that does not exist. No step
makes a request to it: the session has no archive, and no hybrid <code>find</code> is called. No real account, session, journal or credential
was read.</li>
<li>Keys were sent through a private tmux server; each step waited for the text it must show before it was captured. After each step that
writes, the green line says what stood at the path of the switch file and what the extension's own reader (<code>readHybridSwitch</code>, of
the same build) says of it. Besides the switch file the agent directory held, at each of these looks, only what the fixture and Pi itself put there:
<code>{others}</code>.</li>
<li>Each step is shown at 100 and at 60 columns; the two widths are two runs of the same journey. Under each picture is the same pane as text.</li>
</ul>
<p class="limits">Limits. A picture is the grid of cells that {tmux} reports, drawn with DejaVu Sans Mono: not the pixels of a terminal, its
font or its handling of bold. The colours are those of Pi's built-in dark theme as Pi sent them; the owner's theme was not read, and the
background is the drawing script's assumption. The author cannot view images here: the text captures were read, and every step was checked
by the text it waited for. At 60 columns the settings pane cuts the end of a row with an ellipsis and breaks a long path inside a word, as it
did before this change; the note of a row is repeated in full under the rows.</p>

<h2 id="journey">The journey</h2>
{steps}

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
    files = {}
    for line in (captures / "files.txt").read_text(encoding="utf-8").splitlines():
        found = re.match(r"(\d+) columns, ([^:]+): (.*?); the reader: (.*?); the agent directory: (.*)$", line)
        if found:
            files[(int(found[1]), found[2])] = (found[3], found[4], found[5].split())
    others = sorted({name for _at, _said, names in files.values() for name in names} - {"context-archive-hybrid.json"})
    provenance = (captures / "provenance.txt").read_text(encoding="utf-8").splitlines()
    field = lambda name: next(line.split(": ", 1)[1] for line in provenance if line.startswith(f"{name}: "))
    loaded = [line for line in provenance if line.startswith("/nix/store/")]
    blocks = []
    for number, (name, caption, entry) in enumerate(STEPS, start=1):
        cells = []
        for width in WIDTHS:
            shutil.copyfile(captures / f"{name}-{width}.pane.png", site / "img" / f"{name}-{width}.png")
            text = html.escape(pane_text(captures / f"{name}-{width}.txt"))
            cells.append(f'<figure><img src="img/{name}-{width}.png" alt="step {number}, {width} columns"><figcaption>{width} columns</figcaption>'
                         f"<details><summary>as text</summary><pre>{text}</pre></details></figure>")
        at = ""
        if entry is not None:
            said = {files[(width, entry)][:2] for width in WIDTHS}
            if len(said) != 1:
                sys.exit(f"evidence-page: the two runs differ at '{entry}': {said}")
            (stood, reader), = said
            at = f'<p class="file">At the path of the switch file: {html.escape(stood)}. The reader: <code>{html.escape(reader)}</code></p>'
        blocks.append(f'<div class="state"><p class="caption"><b>{number}.</b> {caption}</p>{at}<div class="pair">{"".join(cells)}</div></div>')
    page = PAGE.format(mockup=MOCKUP, earlier=EARLIER, commit=html.escape(field("commit")), tmux=html.escape(field("tmux")),
                       loaded=html.escape(", ".join(loaded)), others=html.escape(", ".join(others)),
                       steps="\n".join(blocks), differences="\n".join(f"<li>{item}</li>" for item in DIFFERENCES))
    (site / "index.html").write_text(page, encoding="utf-8")
    print(f"{len(STEPS)} steps, {len(STEPS) * len(WIDTHS)} panes in {site}")


if __name__ == "__main__":
    main()

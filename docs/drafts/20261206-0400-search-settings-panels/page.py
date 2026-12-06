#!/usr/bin/env python3
"""Builds the page of the mockup from the captures that capture.sh made.

usage: page.py CAPTURES SITE

SITE gains index.html and img/NAME.png, the panes alone. The page loads nothing from outside and runs no script.
"""
import html
import shutil
import sys
from pathlib import Path

WIDTHS = (100, 60)


def frames(name: str, caption: str) -> str:
    """One state at both widths, the wide one first."""
    cells = "".join(
        f'<figure><img src="img/{name}-{width}.png" alt="{html.escape(caption)}, {width} columns"><figcaption>{width} columns</figcaption></figure>'
        for width in WIDTHS)
    return f'<div class="state"><p class="caption">{caption}</p><div class="pair">{cells}</div></div>'


def section(states: list[tuple[str, str]]) -> str:
    return "\n".join(frames(name, caption) for name, caption in states)


TODAY_ARCHIVE = [
    ("today-archive-status", "<code>/context-archive</code>: the status pane. Nothing of it names the hybrid mode."),
    ("today-archive-details", "Its complete text behind <code>d</code>, without a switch file: no line of the mode."),
    ("today-archive-details-switch-on",
     "The same text in a session that started with the switch file written by hand (<code>{\"version\":1,\"enabled\":true}</code>) and no "
     "embedding service: the last line is all that shows the mode today."),
    ("today-archive-details-switch-faulty", "The same with a file that is no JSON: the last line gives the reason."),
    ("today-archive-settings-session", "<code>/context-archive settings</code>, as it opens: the tab of the session. Two rows."),
    ("today-archive-settings-global", "The same pane on the tab <em>global</em>."),
]
TODAY_HISTORIAN = [
    ("today-historian-status", "<code>/historian</code>: the status pane. Nothing of it names the mode <em>hybrid</em> of <code>historian_recall</code>."),
    ("today-historian-details",
     "The end of its complete text behind <code>d</code>. The last line is the status line of the index; where the host's settings name an "
     "embedding service it ends with <q>Search by meaning: …</q>, and here, without settings, it says nothing of it."),
    ("today-historian-settings", "<code>/historian settings</code>, tab <em>global</em>, with the row <em>Chronicle upload</em> selected: the "
     "precedent of an on/off row whose global value is stored in a file of its own and whose description says what it still needs."),
]
SETTINGS = [
    ("mock-archive-settings-off-session",
     "<b>Off, as shipped; the pane as it opens (tab <em>session</em>).</b> The new third row. The switch is one file of the account, so on the "
     "tabs <em>session</em> and <em>project</em> the row is closed: a dot under HERE, no key that changes it, and the reason where the pane "
     "otherwise says where the tab is stored."),
    ("mock-archive-settings-off", "<b>Off, tab <em>global</em>.</b> No switch file: HERE reads <em>inherit</em>, and <code>space</code> is offered."),
    ("mock-archive-settings-staged", "<b>After <code>space</code>.</b> Staged, not saved: the pane's own mark, count and <code>^S save</code>."),
    ("mock-archive-settings-saved",
     "<b>After <code>^S</code>.</b> The file is written. The session that is running started without the mode and keeps running without it: the "
     "row says so until it is started again."),
    ("mock-archive-settings-on", "<b>On, in a session that started with it.</b> No note. <code>r inherit</code> removes the file."),
    ("mock-archive-settings-no-service",
     "<b>On, and the host's settings name no embedding service.</b> The note the Historian's upload row uses for a missing destination; the "
     "description says which option names a service."),
    ("mock-archive-settings-faulty",
     "<b>A file that is not the switch.</b> The mode is off; the row recedes as every switched-off row with a note does, and the description "
     "begins with the reason. Saving a value replaces the file."),
    ("mock-archive-settings-managed",
     "<b>Set by the host's configuration.</b> The path is a symbolic link (Home Manager links files into the Nix store): the value is shown as "
     "<em>managed</em>, the row is closed on this tab too, and nothing is written."),
]
STATUS = [
    ("mock-archive-status-off", "<b>Off, as shipped.</b> One quiet fact in a group of its own, which says where the switch is."),
    ("mock-archive-status-on-not-begun", "<b>On, before the first boundary with archives.</b> The fact <em>Embedding</em> appears while the switch is on."),
    ("mock-archive-status-on", "<b>On, embedding under way.</b> The counts are those of today's status line."),
    ("mock-archive-status-on-request-failed",
     "<b>On, the last request to the service failed, and some passages cannot be embedded in this session.</b> Counts that are zero are left out."),
    ("mock-archive-status-no-service", "<b>On, no embedding service configured.</b>"),
    ("mock-archive-status-faulty", "<b>A faulty switch file.</b>"),
    ("mock-archive-status-failed", "<b>The semantic half failed in this session.</b>"),
    ("mock-archive-status-saved-on", "<b>Switched on after this session started.</b>"),
    ("mock-archive-status-saved-off", "<b>Switched off after this session started.</b> The session goes on embedding until it is started again."),
    ("mock-archive-status-managed", "<b>Set by the host's configuration.</b>"),
]
HISTORIAN = [
    ("mock-historian-status-no-service", "<b>No settings file.</b> The mode does not exist; one quiet fact says why."),
    ("mock-historian-status-faulty-settings", "<b>A settings file that the engine's reader refuses.</b>"),
    ("mock-historian-status-available", "<b>A service is configured; no hybrid find yet in this session.</b>"),
    ("mock-historian-status-ranked", "<b>After a hybrid find.</b>"),
    ("mock-historian-status-refused", "<b>The last hybrid find was refused.</b>"),
    ("mock-historian-status-failed", "<b>The mode failed for the session.</b>"),
]
ALTERNATIVE = [
    ("mock-historian-settings-switch",
     "<b>Not proposed; for the owner to choose or reject.</b> A row <em>Recall by meaning</em> in the Historian's settings, on by default so that "
     "nothing changes for a host that has a service today."),
]

PAGE = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Search settings in the panes: today and proposed</title>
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
  table {{ border-collapse: collapse; margin: 10px 0 18px; }}
  th, td {{ border: 1px solid #333842; padding: 6px 10px; vertical-align: top; text-align: left; }}
  th {{ background: #1c2026; }}
  td.kind {{ white-space: nowrap; }}
  .new {{ color: #e0b050; }}
  .show {{ color: #7fc79b; }}
  nav a {{ color: #8fb8e8; margin-right: 14px; }}
</style>
</head>
<body>
<main>
<h1>Search settings in the panes: today and proposed</h1>
<p>A mockup for the owner to confirm before anything is implemented. Repository <code>ponygirls</code>, commit <code>3ff457ff8</code>;
extensions <code>ponygirls-context-archive</code> (tool <code>context_recall</code>) and <code>ponygirls-historian</code>
(tool <code>historian_recall</code>).</p>
<p class="ask"><b>Asked of the owner:</b> confirm the proposed panes, or say what to change, and answer the questions at the end by their numbers.
No source of an extension is changed until then.</p>
<nav><a href="#today">Today</a><a href="#settings">Proposed: settings row</a><a href="#status">Proposed: archive status</a>
<a href="#historian">Proposed: Historian status</a><a href="#alternative">Alternative</a><a href="#legend">Legend</a>
<a href="#effect">When a change takes effect</a><a href="#questions">Questions</a></nav>

<h3>What the pictures are</h3>
<ul>
<li><b>Today</b>: the real panes of Pi 1.8.0 with the two extensions built from the commit above.</li>
<li><b>Proposed</b>: the same Pi drawing the proposed rows through the components the real panes use. A mock extension gives fixed values to
the real settings controller, to the real facts pane, and to the functions with which the two extensions make today's facts. The settings pane is
a copy of the shared one with one change: a row can be closed on a tab. No switch file, settings file or journal is read or written by the mockup.</li>
<li>Everything ran in an account made for it: an agent directory, a home and a project under the runtime directory, a scripted model on the
loopback interface, no embedding service. The paths that begin with <code>/run/user/</code> are that account's; on a real account they begin
with the home directory and are shorter. The service <code>embed.example.net</code>, the counts and the reasons in the proposed panes are invented.</li>
<li>Each state is shown at 100 and at 60 columns.</li>
</ul>
<p class="limits">Limits. A picture is the grid of cells that tmux 3.8 reports, drawn with DejaVu Sans Mono: not the pixels of a terminal, its font
or its handling of bold. The colours are those of Pi's built-in dark theme as Pi sent them; the owner's theme was not read, and the background
is the drawing script's assumption. At 60 columns the settings pane cuts the end of a row with an ellipsis and breaks a long path inside a word; both
are what the shared pane does today (see the first section), and a row's note is repeated in full under the rows.</p>

<h2 id="today">1. Today</h2>
<h3>Context archive</h3>
{today_archive}
<h3>Historian</h3>
{today_historian}

<h2 id="settings">2. Proposed: a row in the archive's settings pane</h2>
<p>One new row, <em>Hybrid search (experiment)</em>, under the two that exist. It is the on/off row the panes already have
(<code>space</code> toggles, <code>^S</code> saves, <code>r</code> inherits). Its value is the switch file
<code>~/.pi/agent/context-archive-hybrid.json</code>, in the form the extension reads today.</p>
{settings}

<h2 id="status">3. Proposed: two facts in the archive's status pane</h2>
<p>A second group under the facts that exist: <em>Hybrid</em>, always, with the state first; <em>Embedding</em>, only while the switch is on in
the file or in the running session. The title of the pane and the <code>/pony</code> overview stay as they are: the experiment does not change
the state of the archive.</p>
{status}

<h2 id="historian">4. Proposed: one fact in the Historian's status pane</h2>
<p>The Historian's mode has no switch: it exists whenever the host's settings name an embedding service, and it sends something only inside a
hybrid <code>find</code>. The proposal is to show that, as one fact at the end of the second group.</p>
{historian}

<h2 id="alternative">5. Alternative: a switch of the Historian's own</h2>
{alternative}
<p>What it would take, since nothing of it exists: a fourth setting in the Historian's layered settings (the global file <code>historian.json</code>,
the project's configuration and the session's records, each with its validation, and a Historian of an older version refuses a file with a member it
does not know); the choice between the plain and the ranking tool made from the setting and the service together; the README and the tests of the
settings and of the tool. A running session could follow a change at once: the Historian already registers the tool again when its state changes.
What it would buy is small: with the mode available and never called, nothing is sent.</p>

<h2 id="legend">6. Legend: what each row does, and what is new</h2>
<table>
<tr><th>Row</th><th>What it does</th><th>Kind</th></tr>
<tr><td>Settings: <em>Hybrid search (experiment)</em>, tab <em>global</em></td>
<td><code>space</code> then <code>^S</code> writes <code>{{"version":1,"enabled":true}}</code> or <code>…false}}</code> to the switch file;
<code>r</code> then <code>^S</code> removes the file. EFFECTIVE is what the next session start will read.</td>
<td class="kind new">new: writing the file</td></tr>
<tr><td>The same row, tabs <em>session</em> and <em>project</em></td>
<td>Closed: shows the value, changes nothing, says to use the tab <em>global</em>.</td>
<td class="kind new">new, shared: a row closed on a tab</td></tr>
<tr><td>The same row where the file is a symbolic link</td>
<td>Closed on every tab; the value is shown as <em>managed</em>; the file is not replaced.</td>
<td class="kind new">new: the link is told apart</td></tr>
<tr><td>Its note <em>needs an embedding service</em> / <em>search settings refused</em></td>
<td>The switch is on and the mode would be refused. Known from <code>search-defaults.json</code>, read with the engine's reader when the pane opens;
no request is made.</td>
<td class="kind new">new: a read of the settings file with the switch off</td></tr>
<tr><td>Its note <em>not in this session yet: /reload</em> / <em>this session keeps it until /reload</em></td>
<td>The saved value and the running session differ.</td><td class="kind show">display</td></tr>
<tr><td>Its note <em>switch file faulty</em> and the reason in the description</td>
<td>What <code>readHybridSwitch</code> says today.</td><td class="kind show">display</td></tr>
<tr><td>Status: <em>Hybrid</em></td>
<td>off / on with the engine's counts / refused / failed / faulty file, and how the saved switch differs from the session. The values are those
behind today's last status line; the saved switch is read again when the pane opens.</td>
<td class="kind show">display</td></tr>
<tr><td>Status: <em>Embedding</em></td>
<td>The service's host, or that none is configured, or why its settings are refused; the last failed request.</td>
<td class="kind show">display, with the host kept from the settings</td></tr>
<tr><td>Historian status: <em>Hybrid</em></td>
<td>available or not and why; the last hybrid find; a failure. The values are those behind today's <q>Search by meaning</q> sentence.</td>
<td class="kind show">display</td></tr>
</table>

<h2 id="effect">7. When a change takes effect</h2>
<ul>
<li>The archive reads the switch file once, when a session starts: a new Pi, <code>/new</code>, <code>/resume</code>, <code>/fork</code> and
<code>/reload</code>. A running session does not follow a change, in either direction: switched on, it gains the mode at its next start;
switched off, it goes on embedding at its boundaries until its next start. The row and the status fact say so while the two differ.</li>
<li>The embedding service is read from <code>search-defaults.json</code> once a session, at the first boundary with archives or the first hybrid
<code>find</code>. Home Manager writes that file from <code>programs.pi.search.embedding</code>; no pane changes it.</li>
<li>The Historian reads the same settings once at each session start; its mode follows them at the next start.</li>
</ul>

<h2 id="questions">8. Questions for the owner</h2>
<ol>
<li><b>Where the archive's switch can be set.</b> (a, proposed) On the tab <em>global</em> only, with the small addition to the shared pane that
closes the row on the other tabs. (b) The same without that addition: the row can be staged on any tab, and saving outside <em>global</em> is
refused with the reason. (c) A full layered setting, session over project over global: a trial in one session, at the cost of storage in the
session's records and in project files, and a session's own value applies only after <code>/reload</code>.</li>
<li><b>The Historian.</b> (a, proposed) The fact of section 4 and no switch. (b) Also the switch of section 5.</li>
<li><b>Should the session in which the switch is saved follow at once?</b> (a, as the code is and as the mockup shows) No: every session at its
next start. (b) Yes, in both directions, by doing at the save what a session start does; other running sessions still wait for their start.
(c) Only when switching off, so that off stops the sending of that session immediately.</li>
<li><b>May the settings pane read <code>search-defaults.json</code> while the switch is off</b>, so that it can say before one switches on that
no service is configured? Today nothing touches that file without the switch. Proposed: yes, when the pane opens, and nothing else.</li>
<li><b>A command beside the pane</b> for print and RPC mode, as the other settings have
(<code>/context-archive hybrid on|off|inherit</code>)? Proposed: not in this step.</li>
<li><b>Words.</b> The label <em>Hybrid search (experiment)</em>, the facts <em>Hybrid</em> and <em>Embedding</em>, and showing the host of the
embedding service: as shown, or other words?</li>
</ol>
</main>
</body>
</html>
"""


def main() -> None:
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    captures, site = Path(sys.argv[1]), Path(sys.argv[2])
    (site / "img").mkdir(parents=True)
    groups = {"today_archive": TODAY_ARCHIVE, "today_historian": TODAY_HISTORIAN, "settings": SETTINGS, "status": STATUS,
              "historian": HISTORIAN, "alternative": ALTERNATIVE}
    for states in groups.values():
        for name, _caption in states:
            for width in WIDTHS:
                shutil.copyfile(captures / f"{name}-{width}.pane.png", site / "img" / f"{name}-{width}.png")
    (site / "index.html").write_text(PAGE.format(**{key: section(states) for key, states in groups.items()}), encoding="utf-8")


if __name__ == "__main__":
    main()

"""Editable artifacts over real Chromium + the owned server, PostgreSQL and filesystem.

Behavioral-Active / Effectual / Good Communication: the form of a Markdown document in the viewer and the script for
an artifact's own pages are driven as a reader drives them, in both hosting modes, and what they stored is read
back through the management API.
"""
import json
import os
from pathlib import Path
import subprocess
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import browser_fixtures as bf

FORM = """# Rebuild decisions

## When

<label><input type="radio" name="window" value="tonight"> Tonight</label>
<label><input type="radio" name="window" value="weekend" checked> Saturday morning</label>

## Scope

- [x] Rebuild the lexical index
- [ ] Rebuild the embedding index

Shards per node: <select name="shards"><option>2</option><option selected>4</option><option>8</option></select>

Areas: <label><input type="checkbox" name="areas" value="search"> Search</label> <label><input type="checkbox" name="areas" value="viewer" checked> Viewer</label>

## Notes

Reviewer: <input type="text" name="reviewer" placeholder="your name">

Title: <input type="text" name="title">

<textarea name="notes" rows="3" placeholder="Anything the agent should know"></textarea>

<button name="decision" value="approve">Approve</button>
<button name="decision" value="reject">Send back</button>
""".encode()

PLAIN = b"""# Plain

- [x] done
- [ ] pending

<textarea name="notes"></textarea>

<input type="text" name="x" value="untrusted">
"""

HOSTILE = b"""# Hostile

- [x] A genuine task

<span data-manure-task="7" role="img" aria-label="Completed task">\xe2\x98\x91</span> forged

<input type="file" name="upload"> <input type="password" name="secret"> <input type="hidden" name="hidden" value="h"> <input type="image" name="img" src="https://attacker.invalid/x.png" alt="x"> <input type="number" name="n">

Handler: <input type="text" name="handler" onchange="window.__viewerExecuted=true" oninput="window.__viewerExecuted=true" onfocus="window.__viewerExecuted=true" autofocus>

Twice: <input type="text" name="reviewer"> <input type="text" name="reviewer">

<form action="https://attacker.invalid/submit" method="post"><input type="text" name="inform"> <button name="go" value="1">Go</button></form>

<button name="decision" value="x" formaction="https://attacker.invalid/act">Decide</button>

Padded: <input type=" number " name="padded"> <input type=" IMAGE " name="img2" src="picture.png" alt="x"> <input type="text"> <input>

Spaced: <input type="text" name=" spaced ">

<input type="radio" name="a" value="1" checked> <input type="radio" name="manure-choice-1" value="2" checked>

<input type="checkbox" name="dup" value="v" checked> <input type="checkbox" name="dup" value="v">

<select name="same"><option value="s">first</option><option value="s" selected>second</option><option value="c">third</option></select>

<textarea name="LONGNAME"></textarea>

<textarea name=""></textarea>

<input type="radio" name="twice" value="s" checked> <input type="radio" name="twice" value="s" checked>

Fixed: <input type="text" name="fixed" value="shown" readonly> <input type="text" name="off" value="declared off" disabled>

<select name="none" size="2"><option>Q</option><option>A</option></select>

<select name="multi" multiple><option value="a">A1</option><option value="b">B</option><option value="a" selected>A2</option></select>
""".replace(b"LONGNAME", b"x" * 129)

# A field of one line and a text area, for stored values that they show differently from how they are stored.
LINES = b"""# Lines

One line: <input type="text" name="k">

<textarea name="t" rows="3"></textarea>
"""

# Words about the marks of a form, and no control.
PROSE = b"""# About forms

Explain this attribute: data-manure-key="k" and data-manure-task="1".

<div data-manure-key="k">not a control</div>
"""

PDF_FORM = b"""# Controls in a PDF

<pre>Name: <input type="text" name="k"></pre>

Day: <select name="day"><option value="f" label="Friday">F</option><option value="s">Sat</option></select>

<button name="go" value="1">Go<span hidden> hidden words</span></button>
"""

INDEX = """<!doctype html><meta charset="utf-8"><title>Board</title>
<h1>Board</h1><pre id="out"></pre><p id="error"></p><button id="go">Add</button>
<script type="module">
  import { load, save, ValuesError } from './__manure/editable.js';
  const show = state => {
    document.querySelector('#out').textContent = JSON.stringify(state.values);
    document.body.dataset.revision = String(state.revision);
    document.body.dataset.editable = String(state.editable);
  };
  let state = await load();
  show(state);
  document.querySelector('#go').addEventListener('click', async () => {
    try {
      state = await save({ counter: (state.values.counter ?? 0) + 1, board: { columns: ['todo', 'done'], 'é𐐀': null } });
      show(state);
    } catch (error) { document.querySelector('#error').textContent = error instanceof ValuesError ? error.code : 'defect: ' + error; }
  });
  document.body.dataset.ready = '1';
</script>
""".encode()

NESTED = b"""<!doctype html><meta charset="utf-8"><title>Nested</title><pre id="out"></pre>
<script type="module">
  import { load } from '../__manure/editable.js';
  document.querySelector('#out').textContent = JSON.stringify((await load()).values);
  document.body.dataset.ready = '1';
</script>
"""

BOUND = b"""<!doctype html><meta charset="utf-8"><title>Bound</title>
<body data-manure-bind>
<form action="https://attacker.invalid/submit"><input type="text" name="reviewer"></form>
<label><input type="checkbox" name="approved"> Approved</label>
<label><input type="radio" name="size" value="s"> S</label> <label><input type="radio" name="size" value="m" checked> M</label>
<select name="colour"><option>red</option><option selected>blue</option></select>
<input type="number" name="count" value="3">
<button id="save" data-manure-save>Save</button> <span id="status" data-manure-status></span>
<button name="decision" value="ship">Ship</button>
<script type="module" src="__manure/editable.js"></script>
</body>
"""


# A form whose root is a form element with a control named as one of its own members, and controls that were changed
# before the script bound them.
EARLY = b"""<!doctype html><meta charset="utf-8"><title>Early</title>
<form data-manure-bind action="https://attacker.invalid/submit">
<input type="text" name="early"> <input type="text" name="querySelectorAll"> <input type="text" name="addEventListener">
<select name="tone"><option>low</option><option selected>mid</option><option>high</option></select>
<label><input type="checkbox" name="kept" checked> Kept</label>
<button id="send">Send</button> <span id="status" data-manure-status></span>
</form>
<script>
  document.querySelector('[name=early]').value = 'typed early';
  document.querySelector('[name=tone]').value = 'high';
  // What became of each submission of the form, read once every listener has had it. On the document: this form
  // has a control named addEventListener, which stands before the form's own method of that name.
  document.addEventListener('submit', event => setTimeout(() => {
    document.body.dataset.submits = (document.body.dataset.submits ?? '') + (event.defaultPrevented ? 'held ' : 'sent ');
  }));
</script>
<script type="module" src="__manure/editable.js"></script>
"""

# Radios of one name in two forms of one bound element: the browser makes two groups of them, and the form is the
# first one's. The page declares the radio of the second form chosen.
GROUPS = b"""<!doctype html><meta charset="utf-8"><title>Groups</title>
<body data-manure-bind>
<form><label><input type="radio" name="r" value="a"> A</label> <label><input type="radio" name="r" value="c"> C</label></form>
<form><label><input type="radio" name="r" value="b" checked> B</label></form>
<button id="save" data-manure-save>Save</button>
<script type="module" src="__manure/editable.js"></script>
</body>
"""

# What takes no part in a form of a page, and what the page decides before the values are read: two radios of one
# value, a name that is no key, a button around a save element, a control inside a save element, a control that the
# page adds after the script ran, and a start value that the page computes while the values are read (the second
# module runs once the first has started to read them).
RULES = b"""<!doctype html><meta charset="utf-8"><title>Rules</title>
<body data-manure-bind>
<input type="radio" name="twice" value="s" checked> <input type="radio" name="twice" value="s" checked>
<input type="text" name="fixed" value="shown" readonly>
<input type="text" name="k">
<input type="text" name="computed">
<input type="text" name="">
<button id="around" name="d" value="yes"><span id="inner" data-manure-save>Save</span></button>
<div data-manure-save><input type="text" name="inside"></div>
<span id="status" data-manure-status></span>
<script type="module" src="__manure/editable.js"></script>
<script type="module">
  document.body.append(Object.assign(document.createElement('input'), { type: 'text', name: 'late' }));
  document.querySelector('[name=computed]').defaultValue = 'computed by the page';
</script>
</body>
"""

# A page whose values cannot be read: its controls stay as the page made them.
FAILING = b"""<!doctype html><meta charset="utf-8"><title>Failing</title>
<body data-manure-bind>
<input type="checkbox" name="c" value="v"> <input type="checkbox" name="c" value="v" checked>
<input type="text" name="t" value="as written" disabled>
<script type="module" src="__manure/editable.js"></script>
</body>
"""

# A page that follows the state of its form by the event alone.
FOLLOWING = b"""<!doctype html><meta charset="utf-8"><title>Following</title>
<body data-manure-bind>
<input type="text" name="note"> <span id="status" data-manure-status></span>
<script>
  document.body.addEventListener('manure:state', event => {
    document.body.dataset.seen = (document.body.dataset.seen ?? '') + event.detail.phase + ':' + event.detail.error + ' ';
  });
</script>
<script type="module" src="__manure/editable.js"></script>
</body>
"""


class EditableBrowserTests(unittest.TestCase):
    def run_editable(self, mode):
        viewer_dir = Path(os.environ.get("MANURE_TEST_VIEWER_DIR", str(
            Path(__file__).resolve().parents[1] / "web/viewer/dist"))).resolve()
        self.assertTrue((viewer_dir / "editable.js").is_file(),
                        f"Viewer bundle missing: {viewer_dir / 'editable.js'}; build viewer assets first")
        fix = bf.start_server(suffix_mode=mode, config_overrides={
            "viewer_dir": str(viewer_dir), "rate_limit_per_min": 10000, "login_rate_per_min_per_ip": 1000})
        self.addCleanup(fix.close)
        auth = {"Authorization": f"Bearer {fix.identity.token}"}
        records = {}

        def current(command):
            answer = fix.http.current(fix.api_base, command, headers=auth)
            self.assertEqual(answer.status, 200, answer.json())
            return answer.current_result

        def upload(key, files, *, visibility="public", kind="file", editable=True):
            record = bf.upload_fixture(fix, name="editable-" + key, kind=kind, visibility=visibility, files=files)
            record["content_url"] = bf.content_url_for(fix, record["artifact_id"])
            if editable:
                self.assertTrue(current(bf.cp.Command_SetEditable(record["artifact_id"], True)).values.editable)
            records[key] = record

        upload("form", {"form.md": FORM})
        upload("plain", {"plain.md": PLAIN}, editable=False)
        upload("hostile", {"hostile.md": HOSTILE})
        upload("closed", {"form.md": FORM})
        earlier = bf.cp.ValueChange([bf.cp.ValueEntry("window", '"tonight"'), bf.cp.ValueEntry("task-2", "true"),
                                     bf.cp.ValueEntry("reviewer", '"an earlier reader"')], [])
        current(bf.cp.Command_PutValues(records["closed"]["artifact_id"], earlier))
        current(bf.cp.Command_SetEditable(records["closed"]["artifact_id"], False))
        upload("closing", {"form.md": FORM})
        upload("saving", {"form.md": FORM})
        upload("external", {"form.md": FORM}, visibility="external")
        upload("listing", {"README.md": FORM, "data.txt": b"beside the form\n"}, kind="dir")
        upload("prose", {"prose.md": PROSE})
        # A history and no values, closed: the document is no form.
        upload("emptied", {"form.md": FORM})
        for change in (bf.cp.ValueChange([bf.cp.ValueEntry("reviewer", '"gone again"')], []), bf.cp.ValueChange([], ["reviewer"])):
            current(bf.cp.Command_PutValues(records["emptied"]["artifact_id"], change))
        current(bf.cp.Command_SetEditable(records["emptied"]["artifact_id"], False))
        upload("pdf", {"controls.md": PDF_FORM})
        current(bf.cp.Command_PutValues(records["pdf"]["artifact_id"], bf.cp.ValueChange([bf.cp.ValueEntry("k", '"Alice"')], [])))
        upload("forms", {"early.html": EARLY, "groups.html": GROUPS, "following.html": FOLLOWING, "rules.html": RULES, "failing.html": FAILING}, kind="dir")
        # Stored as an agent may store them: an object written over several lines, and a string with a carriage return.
        upload("lines", {"lines.md": LINES})
        current(bf.cp.Command_PutValues(records["lines"]["artifact_id"], bf.cp.ValueChange(
            [bf.cp.ValueEntry("k", '{\n"n":1\n}'), bf.cp.ValueEntry("t", '"a\\r\\nb"')], [])))
        upload("page", {"index.html": INDEX, "sub/page.html": NESTED, "bound.html": BOUND}, kind="dir")
        payload = {"base": fix.api_base, "token": fix.identity.token, "core": bf.playwright_core_path(), "browser": bf.chromium_bin(),
                   "mode": mode, "resolver": bf.HOST_RESOLVER_RULES, "records": records}
        result = subprocess.run([bf.node_bin(), str(Path(__file__).resolve().parent / "browser/editable.mjs")],
                                input=json.dumps(payload).encode(), capture_output=True, timeout=240)
        output = (result.stdout + result.stderr).decode("utf-8", "replace")
        for secret in [fix.identity.token] + [record["external_password"] for record in records.values() if record.get("external_password")]:
            output = output.replace(secret, "[REDACTED]")
        self.assertEqual(result.returncode, 0, output[-12000:])
        report = json.loads(result.stdout)
        self.assertEqual(len(report), 21, report)
        self.assertTrue(all(item["ok"] for item in report), report)
        for item in report:
            print("ok - " + mode + " editable: " + item["name"])
        # What the readers left, as the agent reads it: every edit of an anonymous reader has no author, the one made
        # through the management API has its user, and the history holds every edit in order.
        history = current(bf.cp.Command_ListEdits(records["form"]["artifact_id"], None, 50)).page
        self.assertEqual([edit.revision for edit in history.edits], [5, 4, 3, 2, 1])
        self.assertEqual({edit.author for edit in history.edits}, {None})
        self.assertEqual([entry.key for entry in history.edits[-1].change.set], ["window", "task-2", "shards", "areas", "title", "notes"])
        closed = current(bf.cp.Command_ListEdits(records["closed"]["artifact_id"], None, 50)).page
        self.assertEqual([(edit.revision, edit.author) for edit in closed.edits], [(1, fix.identity.user_id)])

    def test_path_editable_forms_and_pages(self):
        self.run_editable("path")

    def test_subdomain_editable_forms_and_pages(self):
        self.run_editable("separate")


if __name__ == "__main__":
    unittest.main()

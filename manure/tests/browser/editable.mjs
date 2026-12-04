// Editable artifacts in a real browser against the real server: the form of a Markdown document in the viewer and
// the script for an artifact's own pages. Credentials are supplied over stdin and redacted from every failure report.
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { readFile } from "node:fs/promises";
import { createRequire } from "node:module";
import path from "node:path";
import { randomUUID } from "node:crypto";

let raw = "";
for await (const chunk of process.stdin) raw += chunk;
const input = JSON.parse(raw);
const require = createRequire(path.join(input.core, "package.json"));
const { chromium } = require("playwright-core");
const browser = await chromium.launch({ executablePath: input.browser, args: [
  "--no-sandbox", "--disable-dev-shm-usage", "--no-proxy-server",
  `--host-resolver-rules=${input.resolver}`,
] });
const results = [];
const secrets = new Set([input.token, ...Object.values(input.records).map((item) => item.external_password).filter(Boolean)]);
const clean = (error) => {
  let text = String(error.stack || error).split("\n").slice(0, 14).join("\n");
  for (const secret of secrets) if (secret) text = text.split(secret).join("[REDACTED]");
  return text;
};
const record = (key) => input.records[key];
const root = (key) => record(key).content_url.replace(/\/$/, "");
const allowedOrigins = new Set([new URL(input.base).origin, ...Object.keys(input.records).map((key) => new URL(root(key)).origin)]);

/** One case in a context of its own: nothing leaves the fixture's origins, nothing an upload wrote runs, and no
 * browser error is left behind. `run(page, context)`. `hostile`: the document carries inline handlers, whose refusal
 * by the policy the browser reports when the sanitizer parses them; they are counted apart and never ran. */
const check = async (name, run, hostile = false) => {
  const context = await browser.newContext({ acceptDownloads: true, viewport: { width: 1100, height: 900 } });
  const page = await context.newPage();
  page.setDefaultTimeout(15000);
  page.setDefaultNavigationTimeout(20000);
  const offOrigin = [], pageErrors = [], cspErrors = [], blockedInlineHandlers = [], requestURLs = [];
  let dialogs = 0;
  const watch = (tab) => {
    tab.on("dialog", (dialog) => { dialogs++; dialog.dismiss().catch(() => {}); });
    tab.on("pageerror", (error) => pageErrors.push(error.message));
    tab.on("console", (message) => {
      if (message.type() !== "error" || !/content[- ]security[- ]policy|\bcsp\b/i.test(message.text())) return;
      if (/Executing inline event handler violates/i.test(message.text())) blockedInlineHandlers.push(clean(message.text()));
      else if (cspErrors.length < 20) cspErrors.push(clean(message.text()));
    });
  };
  watch(page);
  context.on("page", (tab) => { if (tab !== page) watch(tab); });
  await context.route("**/*", async (route) => {
    const url = new URL(route.request().url());
    if (["http:", "https:"].includes(url.protocol) && !allowedOrigins.has(url.origin)) {
      offOrigin.push(url.origin + url.pathname);
      return route.abort("blockedbyclient");
    }
    return route.continue();
  });
  context.on("request", (request) => requestURLs.push(request.url()));
  await context.addInitScript(() => { window.__viewerExecuted = false; });
  try {
    await run(page, context);
    assert.equal(await page.evaluate(() => window.__viewerExecuted), false, "what an upload wrote must not run");
    assert.equal(dialogs, 0, "no dialog but the one a case expects");
    assert.deepEqual(offOrigin, [], "nothing is requested outside the fixture");
    assert.deepEqual(pageErrors, [], "no uncaught browser error");
    assert.deepEqual(cspErrors, [], "nothing of the viewer is blocked by its policy");
    if (!hostile) assert.deepEqual(blockedInlineHandlers, [], "a document without handlers attempts none");
    for (const secret of secrets) if (secret) assert.equal(requestURLs.some((url) => url.includes(secret)), false, "credential in a URL");
    results.push({ name, ok: true });
  } catch (error) {
    results.push({ name, ok: false, error: clean(error), cspErrors, pageErrors });
  } finally {
    await context.close();
  }
};

const management = async (page, command) => {
  const response = await page.request.post(input.base + "/api/current", {
    headers: { Authorization: "Bearer " + input.token, Origin: input.base },
    data: { requestId: randomUUID(), apiVersion: "1.0.0", command },
  });
  assert.equal(response.status(), 200);
  return response.json();
};
/** The stored values of an artifact as the management API gives them: `{ key: JSON value }`. */
const stored = async (page, key) => {
  const answer = await management(page, { GetValues: { artifactId: record(key).artifact_id } });
  const info = answer.result.ValuesInfo.values;
  return { editable: info.editable, revision: Number(info.revision), values: Object.fromEntries(info.entries.map((entry) => [entry.key, JSON.parse(entry.json)])) };
};

const article = (page) => page.locator("article.markdown");
const control = (page, key) => article(page).locator(`[data-manure-key="${key}"]`);
const chip = (page) => page.locator("#viewer-meta .chip");
const status = (page) => page.locator("#viewer-meta .status");
const saveButton = (page) => page.locator("#viewer-meta .edit-actions .btn-primary");
const discardButton = (page) => page.locator("#viewer-meta .edit-actions .btn:not(.btn-primary)");
/** Opens the one Markdown file of an artifact in the viewer and waits until its form is bound. */
const openForm = async (page, key) => {
  await page.goto(root(key) + "/", { waitUntil: "domcontentloaded" });
  await article(page).waitFor();
  await chip(page).waitFor();
};
const statusIs = (page, pattern) => page.waitForFunction((source) => new RegExp(source).test(document.querySelector("#viewer-meta .status")?.textContent ?? ""), pattern.source);
/** What the bound controls of the form document show. */
const shown = (page) => page.evaluate(() => {
  const of = (key) => [...document.querySelectorAll(`article.markdown [data-manure-key="${key}"]`)];
  return {
    window: of("window").find((radio) => radio.checked)?.value ?? null,
    tasks: [of("task-1")[0].checked, of("task-2")[0].checked],
    shards: of("shards")[0].value,
    areas: of("areas").filter((box) => box.checked).map((box) => box.value),
    reviewer: of("reviewer")[0].value,
    title: of("title")[0].value,
    notes: of("notes")[0].value,
    pressed: of("decision").filter((button) => button.getAttribute("aria-pressed") === "true").map((button) => button.value),
    unsaved: [...document.querySelectorAll("article.markdown [data-unsaved]")].map((element) => element.getAttribute("data-manure-key")),
    disabled: [...document.querySelectorAll("article.markdown [data-manure-key]")].every((element) => element.disabled),
  };
});
const DECLARED = { window: "weekend", tasks: [true, false], shards: "4", areas: ["viewer"], reviewer: "", title: "", notes: "", pressed: [], unsaved: [], disabled: false };
const NOTE = "Skip the embedding rebuild if the queue is above 10k.\nSecond line é𐐀.";

await check("a Markdown form shows what the document declares, marks what is unsaved, discards it, and saves it as one edit", async (page) => {
  await openForm(page, "form");
  assert.equal((await chip(page).innerText()).trim(), "Editable");
  assert.equal(await status(page).innerText(), "Nothing saved yet");
  assert.deepEqual(await shown(page), DECLARED);
  assert.deepEqual([await saveButton(page).count(), await discardButton(page).count()], [1, 1]);
  assert.equal(await saveButton(page).isVisible() || await discardButton(page).isVisible(), false, "nothing to save yet");
  // The controls take the look of the design system and none of the document's names.
  assert.deepEqual(await page.evaluate(() => [...document.querySelectorAll("article.markdown [data-manure-key]")].map((element) =>
    [element.tagName, element.className, element.getAttribute("name")]).filter(([tag, , name]) => tag !== "INPUT" || name === null || !/^manure-choice-\d+$/.test(name))
    .map(([tag, cls, name]) => `${tag}.${cls}:${name}`)),
    ["INPUT.field-choice:null", "INPUT.field-choice:null", "SELECT.field-text:null", "INPUT.field-choice:null", "INPUT.field-choice:null", "INPUT.field-text:null",
      "INPUT.field-text:null", "TEXTAREA.field-text:null", "BUTTON.btn:null", "BUTTON.btn:null"]);
  assert.equal(await page.title(), "form.md · Manure", "a control named title does not rename the document");

  await control(page, "window").first().check();
  await control(page, "task-2").check();
  await control(page, "notes").fill(NOTE);
  await statusIs(page, /^3 unsaved changes$/);
  assert.deepEqual((await shown(page)).unsaved, ["window", "task-2", "notes"]);
  assert.ok(await saveButton(page).isVisible() && await discardButton(page).isVisible());
  assert.deepEqual([await saveButton(page).innerText(), await discardButton(page).innerText()].map((text) => text.trim()), ["Save", "Discard"]);
  // Nothing is stored before the save.
  assert.deepEqual(await stored(page, "form"), { editable: true, revision: 0, values: {} });

  await discardButton(page).click();
  await statusIs(page, /^Nothing saved yet$/);
  assert.deepEqual(await shown(page), DECLARED);

  await control(page, "window").first().check();
  await control(page, "task-2").check();
  await control(page, "notes").fill(NOTE);
  await control(page, "areas").first().check();
  await control(page, "shards").selectOption("8");
  await control(page, "title").fill("T");
  // Changed and changed back: not a change.
  await control(page, "task-1").uncheck();
  await control(page, "task-1").check();
  await statusIs(page, /^6 unsaved changes$/);
  await page.keyboard.press("Control+s");
  await statusIs(page, /^Revision 1 · last saved just now$/);
  await page.locator(".toast").filter({ hasText: "Saved · revision 1" }).waitFor();
  assert.equal(await saveButton(page).isVisible(), false);
  const saved = { window: "tonight", "task-2": true, notes: NOTE, areas: ["search", "viewer"], shards: "8", title: "T" };
  assert.deepEqual(await stored(page, "form"), { editable: true, revision: 1, values: saved });
  assert.deepEqual((await shown(page)).unsaved, []);

  // A button of the document writes its own value at once, with what is unsaved, as one edit.
  await control(page, "reviewer").fill("first reader");
  await article(page).getByRole("button", { name: "Approve", exact: true }).click();
  await statusIs(page, /^Revision 2 · /);
  assert.deepEqual(await stored(page, "form"), { editable: true, revision: 2, values: { ...saved, reviewer: "first reader", decision: "approve" } });
  assert.deepEqual((await shown(page)).pressed, ["approve"]);
});

await check("a second reader finds what was saved, and of two edits of a key the later holds while other keys stay", async (page, context) => {
  await openForm(page, "form");
  await statusIs(page, /^Revision 2 · last saved /);
  const first = await shown(page);
  assert.deepEqual({ ...first, unsaved: undefined }, { window: "tonight", tasks: [true, true], shards: "8", areas: ["search", "viewer"], reviewer: "first reader", title: "T",
    notes: NOTE, pressed: ["approve"], unsaved: undefined, disabled: false });
  // A page that was opened before another reader's edit writes only what its own reader changed.
  const other = await context.newPage();
  await openForm(other, "form");
  await control(other, "reviewer").fill("second reader");
  await saveButton(other).click();
  await statusIs(other, /^Revision 3 · /);
  await control(page, "shards").selectOption("2");
  await control(page, "reviewer").fill("late first reader");
  await saveButton(page).click();
  await statusIs(page, /^Revision 4 · /);
  const after = await stored(page, "form");
  assert.deepEqual([after.revision, after.values.reviewer, after.values.shards, after.values.window, after.values.decision], [4, "late first reader", "2", "tonight", "approve"]);
  // The other page shows the newer values after its next save, and keeps what its reader is typing.
  await control(other, "title").fill("typed meanwhile");
  await other.getByRole("button", { name: "Send back", exact: true }).click();
  await statusIs(other, /^Revision 5 · /);
  const merged = await shown(other);
  assert.deepEqual([merged.reviewer, merged.shards, merged.title, merged.pressed], ["late first reader", "2", "typed meanwhile", ["reject"]]);
});

await check("while a save is on its way the form says so, takes no second save, and keeps what is typed meanwhile as unsaved", async (page, context) => {
  let release;
  const held = new Promise((resolve) => { release = resolve; });
  let writes = 0;
  await context.route("**/__manure/current", async (route) => {
    if (!route.request().postData().includes('"PutValues"')) return route.continue();
    writes++;
    await held;
    return route.continue();
  });
  await openForm(page, "saving");
  await control(page, "reviewer").fill("first");
  await saveButton(page).click();
  await statusIs(page, /^Saving…$/);
  assert.deepEqual([await saveButton(page).isDisabled(), await discardButton(page).isDisabled()], [true, true]);
  assert.deepEqual(await control(page, "decision").evaluateAll((buttons) => buttons.map((button) => button.disabled)), [true, true]);
  // The fields stay open; Ctrl+S and a second click start nothing.
  await control(page, "notes").fill("typed while saving");
  // The key that is being saved is emptied again, back to what it showed before the save.
  await control(page, "reviewer").fill("");
  await page.keyboard.press("Control+s");
  assert.equal(writes, 1);
  release();
  await statusIs(page, /^2 unsaved changes$/);
  assert.deepEqual(await control(page, "decision").evaluateAll((buttons) => buttons.map((button) => button.disabled)), [false, false]);
  assert.deepEqual(await stored(page, "saving"), { editable: true, revision: 1, values: { reviewer: "first" } });
  const after = await shown(page);
  assert.deepEqual([after.reviewer, after.notes, after.unsaved], ["", "typed while saving", ["reviewer", "notes"]]);
  await saveButton(page).click();
  await statusIs(page, /^Revision 2 · /);
  assert.equal(writes, 2);
  assert.deepEqual((await stored(page, "saving")).values, { reviewer: "", notes: "typed while saving" });
});

await check("leaving a form with unsaved changes asks first; a saved form leaves quietly", async (page) => {
  await openForm(page, "form");
  // Real key presses: a browser asks only on a page its reader has touched.
  await control(page, "notes").click();
  await page.keyboard.type(" and more");
  await statusIs(page, /^1 unsaved change$/);
  let asked = 0;
  page.removeAllListeners("dialog");
  page.on("dialog", (dialog) => { asked++; assert.equal(dialog.type(), "beforeunload"); dialog.accept().catch(() => {}); });
  await page.goto(root("plain") + "/", { waitUntil: "domcontentloaded" });
  assert.equal(asked, 1);
  await openForm(page, "form");
  await page.goto(root("plain") + "/", { waitUntil: "domcontentloaded" });
  assert.equal(asked, 1);
});

await check("a document that is not editable and holds no values renders as it always did", async (page) => {
  const posts = [];
  page.on("request", (request) => { if (request.method() === "POST") posts.push(new URL(request.url()).pathname); });
  await page.goto(root("plain") + "/", { waitUntil: "domcontentloaded" });
  await article(page).waitFor();
  await page.waitForFunction(() => document.querySelector("#status").textContent === "");
  assert.equal(await page.locator("#viewer-meta .chip, #viewer-meta .status, .edit-actions").count(), 0);
  assert.equal(await page.locator("#viewer-meta.edit-bar, #viewer-meta.viewer-tools").count(), 0);
  assert.deepEqual(await article(page).evaluate((element) => ({
    inputs: element.querySelectorAll("input").length,
    glyphs: [...element.querySelectorAll('li > span[role="img"]')].map((glyph) => glyph.getAttribute("aria-label")),
    marks: element.querySelectorAll("[data-manure-key], [data-manure-task]").length,
    textarea: element.querySelector("textarea")?.getAttribute("name") ?? null,
  })), { inputs: 0, glyphs: ["Completed task", "Incomplete task"], marks: 0, textarea: "notes" });
  // It declares controls, so the viewer asked once whether they can be filled in; nothing else was posted.
  assert.equal(posts.length, 1);
  assert.match(posts[0], /\/__manure\/current$/);
});

await check("when Manure does not say whether a document can be filled in, it is shown as text with a notice, never as a form that cannot save", async (page, context) => {
  await context.route("**/__manure/current", (route) => route.abort("connectionfailed"));
  await page.goto(root("closed") + "/", { waitUntil: "domcontentloaded" });
  await article(page).waitFor();
  await page.waitForFunction(() => document.querySelector("#status").textContent === "");
  const notice = page.locator("#markdown-preview > .notice");
  assert.equal(await notice.locator(".notice-title").innerText(), "Saved answers could not be loaded");
  assert.match(await notice.innerText(), /Reload the page to try again\./);
  assert.deepEqual(await article(page).evaluate((element) => [element.querySelectorAll("input, [data-manure-key]").length,
    element.querySelectorAll('li > span[role="img"]').length]), [0, 2]);
  assert.equal(await page.locator("#viewer-meta .chip, .edit-actions").count(), 0);
});

await check("a README under a directory listing shows its form read only and says where it is filled in", async (page) => {
  await page.goto(root("listing") + "/", { waitUntil: "domcontentloaded" });
  await article(page).waitFor();
  const notice = page.locator("#markdown-preview > .notice");
  assert.equal((await notice.innerText()).trim(), "This document has inputs. Open README.md to fill them in.");
  assert.deepEqual(await article(page).evaluate((element) => [...element.querySelectorAll("[data-manure-key]")].map((control) => control.disabled)), Array(12).fill(true));
  assert.equal(await page.locator(".edit-actions, .edit-bar").count(), 0);
  await Promise.all([page.waitForURL(root("listing") + "/__manure/view/README.md"), notice.getByRole("link", { name: "Open README.md", exact: true }).click()]);
  await chip(page).waitFor();
  assert.equal((await chip(page).innerText()).trim(), "Editable");
  await control(page, "reviewer").fill("from the README");
  await saveButton(page).click();
  await statusIs(page, /^Revision 1 · /);
  // Back under the listing the answer is shown.
  await page.goto(root("listing") + "/", { waitUntil: "domcontentloaded" });
  await article(page).waitFor();
  await page.waitForFunction(() => document.querySelector('article.markdown [data-manure-key="reviewer"]')?.value === "from the README");
});

await check("a document that only speaks of the marks of a form asks nothing, and a closed artifact without values is no form though it has a history", async (page) => {
  const posts = [];
  page.on("request", (request) => { if (request.method() === "POST") posts.push(new URL(request.url()).pathname); });
  for (const key of ["prose", "emptied"]) {
    await page.goto(root(key) + "/", { waitUntil: "domcontentloaded" });
    await article(page).waitFor();
    await page.waitForFunction(() => document.querySelector("#status").textContent === "");
    assert.equal(await page.locator("#viewer-meta .chip, #viewer-meta .status, .edit-actions, #markdown-preview > .notice").count(), 0, key);
    assert.equal(await article(page).locator("input, [data-manure-key], [data-manure-task]").count(), 0, key);
  }
  // The first has no control to ask about; the second asked once and was told that nothing is stored.
  assert.equal(posts.length, 1);
  assert.match(await article(page).innerText(), /Rebuild decisions/);
  assert.deepEqual(await stored(page, "emptied"), { editable: false, revision: 2, values: {} });
});

await check("only text, checkbox and radio inputs become controls; handlers, focus stealing, forms and forged marks do not survive", async (page) => {
  await openForm(page, "hostile");
  // Whatever the document declares twice or wrongly, nothing of it is somebody's change.
  assert.equal(await status(page).innerText(), "Nothing saved yet");
  const found = await article(page).evaluate((element) => ({
    types: [...new Set([...element.querySelectorAll("input")].map((box) => box.type))].sort(),
    forms: element.querySelectorAll("form").length,
    handlers: [...element.querySelectorAll("*")].filter((node) => [...node.attributes].some((attribute) => attribute.name.startsWith("on") || attribute.name === "formaction")).length,
    keys: [...element.querySelectorAll("[data-manure-key]")].map((node) => node.getAttribute("data-manure-key")),
    sameName: [...element.querySelectorAll('[data-manure-key="reviewer"]')].map((node) => [node.disabled, node.title !== ""]),
    forged: element.querySelectorAll('span[role="img"]').length,
    focused: document.activeElement === document.body,
    sources: element.querySelectorAll("[src]").length,
  }));
  assert.deepEqual(found, { types: ["checkbox", "radio", "text"], forms: 0, handlers: 0,
    keys: ["task-1", "handler", "reviewer", "reviewer", "inform", "go", "decision", "spaced", "a", "manure-choice-1", "x".repeat(129), "", "off", "none"],
    sameName: [[false, false], [true, true]], forged: 1, focused: true, sources: 0 });
  // What the sanitizer trims into another type, and an input without a name, are gone; every input that is left is a
  // declared one.
  assert.deepEqual(await article(page).evaluate((element) => ({
    undeclared: element.querySelectorAll("input:not([data-manure-key])").length,
    // Two groups of the document stay two, though one of them had a name the viewer generates.
    radios: [...element.querySelectorAll('input[type="radio"]')].map((radio) => [radio.checked, radio.name]),
    // A name that is no key, the empty one included, leaves the control out, and it says so.
    unusable: [...element.querySelectorAll("textarea[data-manure-key]")].map((area) => [area.disabled, area.title !== ""]),
    // The form sets the disabled property of its controls itself: a control's own attribute is not kept.
    off: [...element.querySelectorAll('[data-manure-key="off"]')].map((field) => [field.value, field.disabled]),
    none: element.querySelector('[data-manure-key="none"]').selectedIndex,
  })), { undeclared: 0, radios: [[true, "manure-choice-1"], [true, "manure-choice-2"]], unusable: [[true, true], [true, true]],
    off: [["declared off", false]], none: -1 });
  // A select that the document declares without a selection has none again after a choice was discarded.
  await control(page, "none").selectOption("Q");
  await statusIs(page, /^1 unsaved change$/);
  await discardButton(page).click();
  await statusIs(page, /^Nothing saved yet$/);
  assert.equal(await control(page, "none").evaluate((select) => select.selectedIndex), -1);
  // A name with spaces around it is the key without them.
  await control(page, "spaced").fill("trimmed");
  await control(page, "handler").fill("typed");
  await control(page, "inform").fill("in what was a form");
  await page.keyboard.press("Enter");
  await statusIs(page, /^3 unsaved changes$/);
  await article(page).getByRole("button", { name: "Go", exact: true }).click();
  await statusIs(page, /^Revision 1 · /);
  assert.equal(page.url(), root("hostile") + "/");
  assert.deepEqual((await stored(page, "hostile")).values, { handler: "typed", inform: "in what was a form", go: "1", spaced: "trimmed" });
}, true);

await check("a field that shows a stored value differently from how it is stored is not unsaved when it is touched and left as it was", async (page) => {
  await openForm(page, "lines");
  await statusIs(page, /^Revision 1 · /);
  // A field of one line shows the stored object on one line; the text area shows the string's line break as its own.
  assert.deepEqual(await page.evaluate(() => [document.querySelector('[data-manure-key="k"]').value, document.querySelector('[data-manure-key="t"]').value]),
    ['{"n":1}', "a\nb"]);
  for (const key of ["k", "t"]) {
    await control(page, key).click();
    await page.keyboard.press("Control+End");
    await page.keyboard.type("x");
    await statusIs(page, /^1 unsaved change$/);
    await page.keyboard.press("Backspace");
    await statusIs(page, /^Revision 1 · /);
  }
  assert.equal(await saveButton(page).isVisible(), false);
  // Nothing is unsaved, so a save writes nothing: the object stays an object.
  await page.keyboard.press("Control+s");
  assert.deepEqual(await stored(page, "lines"), { editable: true, revision: 1, values: { k: { n: 1 }, t: "a\r\nb" } });
});

await check("a closed form shows what was entered, read only, and a form that is closed during the work says so and keeps what was typed", async (page) => {
  await openForm(page, "closed");
  assert.equal((await chip(page).innerText()).trim(), "Editing closed");
  assert.equal(await status(page).innerText(), "Revision 1 · the answers can be read, not changed");
  const closed = await shown(page);
  assert.deepEqual([closed.window, closed.tasks, closed.reviewer, closed.disabled], ["tonight", [true, true], "an earlier reader", true]);
  assert.equal(await saveButton(page).isVisible(), false);

  await openForm(page, "closing");
  await control(page, "notes").fill("typed before the form was closed");
  await statusIs(page, /^1 unsaved change$/);
  await management(page, { SetEditable: { artifactId: record("closing").artifact_id, editable: false } });
  await saveButton(page).click();
  await statusIs(page, /^Editing was closed: your changes were not saved$/);
  assert.equal((await chip(page).innerText()).trim(), "Editing closed");
  const after = await shown(page);
  assert.deepEqual([after.notes, after.disabled, after.unsaved], ["typed before the form was closed", true, ["notes"]]);
  assert.equal(await saveButton(page).isVisible(), false);
  assert.deepEqual(await stored(page, "closing"), { editable: false, revision: 0, values: {} });
  // What was typed is in this page only: leaving it asks, though nothing more can be saved.
  let asked = 0;
  page.removeAllListeners("dialog");
  page.on("dialog", (dialog) => { asked++; assert.equal(dialog.type(), "beforeunload"); dialog.accept().catch(() => {}); });
  await page.goto(root("plain") + "/", { waitUntil: "domcontentloaded" });
  assert.equal(asked, 1);
});

await check("an external form is filled in after the password, with the reader's grant", async (page) => {
  await page.goto(root("external") + "/", { waitUntil: "domcontentloaded" });
  await page.locator("#password-input").fill(record("external").external_password);
  await page.locator("#unlock-form button[type=submit]").click();
  await chip(page).waitFor();
  await control(page, "reviewer").fill("behind the password");
  await saveButton(page).click();
  await statusIs(page, /^Revision 1 · /);
  assert.deepEqual((await stored(page, "external")).values, { reviewer: "behind the password" });
});

await check("the exported PDF of a form holds what its controls show, unsaved changes included, or says which character it cannot print", async (page) => {
  await openForm(page, "form");
  const exportPdf = page.getByRole("button", { name: "Download PDF", exact: true });
  await exportPdf.waitFor();
  /** One export: the download, or the words of the refusal. */
  const exported = async () => {
    const download = page.waitForEvent("download").then((file) => ({ download: file }));
    // The click replaces the words of an earlier export before it returns, so what is read after it is this export's.
    await exportPdf.click();
    const refusal = page.waitForFunction(() => /^Could not create the PDF/.test(document.querySelector("#status").textContent))
      .then(() => page.locator("#status").innerText()).then((text) => ({ refused: text }));
    // Whichever does not happen ends with the case; it is nobody's failure.
    refusal.catch(() => {}); download.catch(() => {});
    return Promise.race([refusal, download]);
  };
  // The saved note holds a character the PDF fonts do not have: a value is text of the document like any other.
  assert.deepEqual(await exported(), { refused: "Could not create the PDF. PDF fonts do not cover U+10400. You can still download the original." });
  await control(page, "notes").fill("Skip the embedding rebuild if the queue is above 10k.\nSecond line café Привет.");
  const { download, refused } = await exported();
  assert.equal(refused, undefined);
  const bytes = await readFile(await download.path());
  assert.match(bytes.subarray(0, 8).toString(), /^%PDF-/);
  const text = execFileSync("pdftotext", ["-layout", "-", "-"], { input: bytes, encoding: "utf8", timeout: 5000 });
  // Each choice with its label is a line of its own, as on the page.
  assert.match(text, /^\s*◉ Tonight\s*\n\s*○ Saturday morning\s*$/m);
  assert.match(text, /☑\s+Rebuild the lexical index\s*\n\s*☑\s+Rebuild the embedding index/);
  assert.match(text, /Shards per node: 2\s*$/m);
  assert.match(text, /Areas:\s*\n\s*☑ Search\s*\n\s*☑ Viewer/);
  assert.match(text, /Reviewer: late first reader\s*$/m);
  assert.match(text, /Title: typed meanwhile\s*$/m);
  assert.match(text, /Skip the embedding rebuild if the queue is above 10k\.\s*\n\s*Second line café Привет\./);
  assert.match(text, /\[Approve\]\s+\[Send back\]/);
  // Options that are not chosen, placeholders and names of controls are no content.
  assert.doesNotMatch(text, /\b4\b|\b8\b|your name|Anything the agent should know|\bdecision\b|\bwindow\b/);
});

await check("the exported PDF holds a field inside preformatted text, the label of an option as the select shows it, and of a button what is visible", async (page) => {
  await openForm(page, "pdf");
  const [download] = await Promise.all([page.waitForEvent("download"), page.getByRole("button", { name: "Download PDF", exact: true }).click()]);
  const text = execFileSync("pdftotext", ["-layout", "-", "-"], { input: await readFile(await download.path()), encoding: "utf8", timeout: 5000 });
  assert.match(text, /Name: Alice/);
  assert.match(text, /Day: Friday\s*$/m);
  assert.match(text, /\[Go\]/);
  assert.doesNotMatch(text, /hidden words|Sat\b/);
});

const pageReady = (page) => page.waitForFunction(() => document.body.dataset.ready === "1");
const pageValues = async (page) => JSON.parse(await page.locator("#out").innerText());

await check("a page of an artifact reads and writes JSON with the script, from the root and from a directory below it", async (page) => {
  await page.goto(root("page") + "/", { waitUntil: "domcontentloaded" });
  await pageReady(page);
  assert.deepEqual([await pageValues(page), await page.evaluate(() => [document.body.dataset.revision, document.body.dataset.editable])], [{}, ["0", "true"]]);
  await page.locator("#go").click();
  await page.waitForFunction(() => document.body.dataset.revision === "1");
  const board = { columns: ["todo", "done"], "é𐐀": null };
  assert.deepEqual(await pageValues(page), { board, counter: 1 });
  await page.reload({ waitUntil: "domcontentloaded" });
  await pageReady(page);
  await page.locator("#go").click();
  await page.waitForFunction(() => document.body.dataset.revision === "2");
  assert.deepEqual(await pageValues(page), { board, counter: 2 });
  await page.goto(root("page") + "/sub/page.html", { waitUntil: "domcontentloaded" });
  await pageReady(page);
  assert.deepEqual(await pageValues(page), { board, counter: 2 });
  assert.deepEqual((await stored(page, "page")).values, { board, counter: 2 });
});

await check("a page's own save of a closed artifact is refused with the code", async (page) => {
  await management(page, { SetEditable: { artifactId: record("page").artifact_id, editable: false } });
  await page.goto(root("page") + "/", { waitUntil: "domcontentloaded" });
  await pageReady(page);
  assert.equal(await page.evaluate(() => document.body.dataset.editable), "false");
  await page.locator("#go").click();
  await page.waitForFunction(() => document.querySelector("#error").textContent !== "");
  assert.equal(await page.locator("#error").innerText(), "not-editable");
});

await browser.close();
process.stdout.write(JSON.stringify(results));
process.exitCode = results.some((result) => !result.ok) ? 1 : 0;

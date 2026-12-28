const { basename } = require("node:path");
const { clip, withFile, readBytes } = require("./output.cjs");

const REPORT_BYTES = 8 * 1024 * 1024;
const TOTAL_BYTES = 32 * 1024 * 1024;
const REPORT_LIMIT = 256;
const CASE_LIMIT = 20;
const MESSAGE_LINES = 6;
const MESSAGE_BYTES = 1024;
const NAME_BYTES = 256;
const MAX_DEPTH = 128;
const OUTCOMES = { failure: "failures", error: "errors", skipped: "skipped" };
const ENTITIES = { amp: "&", lt: "<", gt: ">", apos: "'", quot: '"' };

function check(valid) {
  if (!valid) throw new Error("not supported JUnit XML");
}

function decode(text) {
  return text.replace(/&(?:(amp|lt|gt|apos|quot|#\d+|#x[0-9a-fA-F]+);)?/g, (_, key) => {
    check(key);
    if (key[0] !== "#") return ENTITIES[key];
    const code = key[1] === "x" ? parseInt(key.slice(2), 16) : Number(key.slice(1));
    check(code === 9 || code === 10 || code === 13 || (code >= 32 && (code < 0xd800 || code > 0xdfff)));
    return String.fromCodePoint(code);
  });
}

// Deliberately a JUnit subset: no DTD, external entities or namespace handling.
function* tokens(xml, scan) {
  const tag = /<(\/?)([\w:.-]+)/y;
  const attribute = /\s+([\w:.-]+)\s*=\s*(?:"([^"<]*)"|'([^'<]*)')/y;
  const end = /\s*(\/?)>/y;
  for (let i = 0; i < xml.length;) {
    check(!scan.expired());
    if (xml[i] !== "<") {
      let next = xml.indexOf("<", i);
      if (next === -1) next = xml.length;
      yield { text: decode(xml.slice(i, next)) };
      i = next;
      continue;
    }
    if (xml.startsWith("<!--", i) || xml.startsWith("<?", i)) {
      const stop = xml[i + 1] === "?" ? "?>" : "-->";
      const next = xml.indexOf(stop, i + 2);
      check(next !== -1);
      i = next + stop.length;
      continue;
    }
    if (xml.startsWith("<![CDATA[", i)) {
      const start = i + "<![CDATA[".length;
      const next = xml.indexOf("]]>", start);
      check(next !== -1);
      yield { text: xml.slice(start, next) };
      i = next + "]]>".length;
      continue;
    }
    tag.lastIndex = i;
    const match = tag.exec(xml);
    check(match);
    const [, closing, name] = match;
    const attrs = Object.create(null);
    i = tag.lastIndex;
    while (!closing) {
      attribute.lastIndex = i;
      const pair = attribute.exec(xml);
      if (!pair) break;
      check(!(pair[1] in attrs));
      attrs[pair[1]] = decode(pair[2] ?? pair[3]);
      i = attribute.lastIndex;
    }
    end.lastIndex = i;
    const terminator = end.exec(xml);
    check(terminator && !(closing && terminator[1]));
    i = end.lastIndex;
    if (!closing) yield { open: name, attrs };
    if (closing || terminator[1]) yield { close: name };
  }
}

function totals() { return { tests: 0, failures: 0, errors: 0, skipped: 0, time: 0 }; }

function add(target, counts) {
  for (const key of Object.keys(target)) target[key] += counts[key];
}

function applyAttributes(counts, attrs) {
  for (const key of Object.keys(counts)) {
    if (attrs[key] === undefined || attrs[key] === "") continue;
    const value = Number(attrs[key]);
    check(Number.isFinite(value) && value >= 0);
    counts[key] = key === "time" ? value : Math.max(value, counts[key]);
  }
}

function parse(xml, filename, scan) {
  const stack = [];
  const cases = [];
  let failed = 0;
  let root;
  for (const token of tokens(xml, scan)) {
    const parent = stack.at(-1);
    if (token.open) {
      check(stack.length < MAX_DEPTH && (!root || parent));
      const name = token.open;
      const ignored = parent?.ignored || name === "system-out" || name === "system-err";
      const frame = { name, attrs: token.attrs, counts: totals(), text: "", ignored };
      if (!parent) root = frame;
      if (name === "testcase") frame.counts.tests = 1;
      stack.push(frame);
    } else if (token.close) {
      const frame = stack.pop();
      check(frame && token.close === frame.name);
      if (frame.ignored) continue;
      const { name, attrs, counts } = frame;
      if (["testsuite", "testsuites", "testcase"].includes(name)) applyAttributes(counts, attrs);
      if (Object.hasOwn(OUTCOMES, name)) {
        counts[OUTCOMES[name]]++;
        if (name !== "skipped") {
          failed++;
          if (cases.length < CASE_LIMIT) {
            const owner = stack.at(-1);
            const suite = stack.findLast(item => item.name === "testsuite");
            const group = suite?.attrs.name || owner.attrs.classname || basename(filename);
            const title = owner.attrs.name || "(unnamed)";
            const message = [attrs.message, frame.text.trim()].filter(Boolean).join("\n")
              .split(/\r?\n/, MESSAGE_LINES).join("\n");
            cases.push(`${name}: ${clip(group, NAME_BYTES)} / ${clip(title, NAME_BYTES)}\n${clip(message, MESSAGE_BYTES)}`);
          }
        }
      }
      if (stack.length) add(stack.at(-1).counts, counts);
    } else if (!parent) {
      check(!token.text.trim());
    } else if (Object.hasOwn(OUTCOMES, parent.name) && parent.text.length < MESSAGE_BYTES) {
      parent.text += token.text.slice(0, MESSAGE_BYTES);
    }
  }
  check(root && !stack.length);
  if (root.name !== "testsuites" && root.name !== "testsuite") return null;
  return { counts: root.counts, cases, failed };
}

class Reports {
  bytesLeft = TOTAL_BYTES;
  filesLeft = REPORT_LIMIT;
  counts = totals();
  cases = [];
  failed = 0;
  valid = 0;
  errors = [];

  constructor(scan) { this.scan = scan; }

  full() {
    if (this.filesLeft && this.bytesLeft && !this.scan.expired()) return false;
    this.scan.limited = true;
    return true;
  }

  read(file) {
    if (this.full()) return;
    this.filesLeft--;
    try {
      const xml = withFile(file, (fd, size) => {
        if (size > REPORT_BYTES || size > this.bytesLeft) {
          this.scan.limited = true;
          throw new Error("oversized report");
        }
        this.bytesLeft -= size;
        return new TextDecoder("utf-8", { fatal: true }).decode(readBytes(fd, 0, size));
      });
      const report = parse(xml, file, this.scan);
      if (!report) return;
      add(this.counts, report.counts);
      this.cases.push(...report.cases.slice(0, CASE_LIMIT - this.cases.length));
      this.failed += report.failed;
      this.valid++;
    } catch { this.errors.push(`Unreadable: ${clip(file, NAME_BYTES)}`); }
  }

  print(out) {
    for (const error of this.errors) if (!out.line(error)) break;
    let printed = 0;
    for (const detail of this.cases) {
      if (!out.line(detail)) break;
      printed++;
    }
    return this.failed - printed;
  }
}

module.exports = { Reports };

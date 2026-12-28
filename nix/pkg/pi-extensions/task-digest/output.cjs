const fs = require("node:fs");
const { StringDecoder } = require("node:string_decoder");
const { stripVTControlCharacters } = require("node:util");

const WINDOW_BYTES = 4 * 1024 * 1024;
const SCAN_MS = 5000;
const OUTPUT_BYTES = 12 * 1024;
const FOOTER_BYTES = 384;

function clip(text, bytes) {
  if (Buffer.byteLength(text) <= bytes) return text;
  const marker = "…";
  const prefix = Buffer.from(text).subarray(0, bytes - Buffer.byteLength(marker));
  return new StringDecoder("utf8").write(prefix) + marker;
}

function withFile(path, read) {
  const fd = fs.openSync(path, fs.constants.O_RDONLY | fs.constants.O_NONBLOCK);
  try {
    const info = fs.fstatSync(fd);
    if (!info.isFile()) throw new Error("not a file");
    return read(fd, info.size);
  } finally { fs.closeSync(fd); }
}

function readBytes(fd, start, length) {
  const buffer = Buffer.alloc(length);
  const count = fs.readSync(fd, buffer, 0, length, start);
  return buffer.subarray(0, count);
}

class Scan {
  deadline = performance.now() + SCAN_MS;
  limited = false;
  sampled = false;
  limits = new Set();

  expired() {
    if (performance.now() < this.deadline) return false;
    this.limits.add("time limit");
    return true;
  }

  *lines() {
    const chunks = withFile(process.env.BG_LOG, (fd, size) => {
      if (size <= WINDOW_BYTES * 2) return [readBytes(fd, 0, size)];
      this.sampled = true;
      const head = readBytes(fd, 0, WINDOW_BYTES);
      const tail = readBytes(fd, size - WINDOW_BYTES, WINDOW_BYTES);
      const newline = tail.indexOf(10);
      return [head.subarray(0, head.lastIndexOf(10) + 1), newline < 0 ? Buffer.alloc(0) : tail.subarray(newline + 1)];
    });
    for (const [index, chunk] of chunks.entries()) {
      if (index > 0) yield null; // No continuity across the unsampled middle.
      for (let start = 0; start < chunk.length;) {
        if (this.expired()) return;
        const newline = chunk.indexOf(10, start);
        const end = newline < 0 ? chunk.length : newline;
        const line = chunk.toString("utf8", start, end);
        yield line.includes("\x1b") ? stripVTControlCharacters(line).trimEnd() : line.trimEnd();
        start = end + 1;
      }
    }
  }
}

class Output {
  text = "";
  truncated = false;

  line(value) {
    const available = OUTPUT_BYTES - FOOTER_BYTES - Buffer.byteLength(this.text) - 1;
    if (Buffer.byteLength(value) > available) {
      this.truncated = true;
      return false;
    }
    this.text += value + "\n";
    return true;
  }

  finish(scan, omittedCases) {
    if (omittedCases) this.text += `${omittedCases} failed/errored cases omitted\n`;
    if (scan.sampled) this.text += "[log sampled: start and end only]\n";
    if (scan.limited) scan.limits.add("file scan limited");
    if (scan.limits.size) this.text += `[results incomplete: ${[...scan.limits].join("; ")}]\n`;
    if (this.truncated) this.text += "[digest truncated]\n";
    process.stdout.write(this.text);
  }
}

module.exports = { Scan, Output, clip, withFile, readBytes };

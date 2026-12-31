/**
 * The live sockets' frames as they cross the run's loopback, read from tcpdump's stream (`namespace.sh` starts tcpdump,
 * which captures every TCP segment on the namespace's loopback into a FIFO in its private `/tmp`). The driver reassembles
 * each TCP stream in memory and keeps nothing of a stream that does not begin with a WebSocket upgrade (a `GET` with
 * `Upgrade: websocket`, or a `101` answer): requests, cookies and bodies are discarded unread and never written. Of an
 * upgraded stream it keeps the control frames (close, ping, pong, with their payloads: nonces and close codes) and, of a
 * binary data frame (a hint, or the page's own ping and its pong; never a message), its length only. Those frames go to
 * `logs/frames.log`.
 *
 * A server's frame is unmasked, a browser's masked. Each frame is read twice: between the browser and the proxy's
 * listener, and between the proxy and the backend (the proxy relays a socket's bytes unchanged).
 */
import { appendFileSync, openSync, readFileSync } from "node:fs";
import { Socket } from "node:net";

const PCAP_HEADER = 24;
const RECORD_HEADER = 16;
const ETHERNET = 14;
const LINKTYPE_ETHERNET = 1;
const START_BOUND_MS = 15_000;
const SYN = 0x02, FIN = 0x01, RST = 0x04;
/** The longest head of a request or an answer the reassembly reads before it gives up on a stream. */
const HEAD_LIMIT = 16_384;
export const OPCODE = { text: 0x1, binary: 0x2, close: 0x8, ping: 0x9, pong: 0xa } as const;

export interface ControlFrame {
  at: number;
  sourcePort: number;
  destinationPort: number;
  opcode: number;
  masked: boolean;
  /** The payload, unmasked (empty for data frames, which are not kept). */
  payload: Buffer;
  length: number;
}

/** A TCP segment toward a watched port: its time, ports, whether it opens a connection, its payload's length; nothing of
 * its content. */
export interface Segment { at: number; sourcePort: number; destinationPort: number; syn: boolean; length: number }

/** The segments toward one port while the watch lasts (`Capture.watch`). */
export interface Watch { segments(): Segment[]; stop(): void }

type Mode = "head" | "frames" | "discard";
interface Stream { next: number; buffer: Buffer; mode: Mode }

export class Capture {
  private readonly frameList: ControlFrame[] = [];
  private readonly streams = new Map<string, Stream>();
  private readonly watches = new Map<number, Segment[]>();
  private pending: Buffer = Buffer.alloc(0);
  private headerRead = false;
  /** Streams the capture lost bytes of (a sequence gap): their frames end there. */
  gaps = 0;

  private stream: Socket | null = null;

  private constructor(private readonly framesLog: string) {}

  /** Stops reading the FIFO (tcpdump then ends on its broken pipe, or by namespace.sh). */
  close(): void { this.stream?.destroy(); this.stream = null; }

  /** Opens tcpdump's FIFO (which lets tcpdump start writing) and resolves once tcpdump listens. */
  static async open(fifo: string, tcpdumpLog: string, framesLog: string): Promise<Capture> {
    const capture = new Capture(framesLog);
    // Read as a pipe of the event loop, never by a blocking read of the thread pool: a read that waits for tcpdump (no
    // segment yet, at start-up) would keep the process from exiting. Opened for reading and writing, so that it never
    // blocks and reads no end before tcpdump opened its side.
    const stream = new Socket({ fd: openSync(fifo, "r+"), readable: true, writable: false });
    capture.stream = stream;
    stream.on("data", (chunk) => capture.feed(chunk as Buffer));
    stream.on("error", (error) => appendFileSync(framesLog, `capture stream error: ${error.message}\n`));
    const deadline = Date.now() + START_BOUND_MS;
    for (;;) {
      let text = "";
      try { text = readFileSync(tcpdumpLog, "utf8"); } catch { /* not written yet */ }
      if (text.includes("listening on")) return capture;
      if (Date.now() > deadline) throw new Error("the capture did not start (logs/tcpdump.log)");
      // tcpdump gives no other signal of its start than this line.
      await new Promise((resolve) => setTimeout(resolve, 100));
    }
  }

  frames(): ControlFrame[] { return [...this.frameList]; }

  /** From now on, every segment toward `port` (its metadata only: a connection opened, a payload's length), until stopped. */
  watch(port: number): Watch {
    if (this.watches.has(port)) throw new Error(`port ${port} is watched already`);
    const segments: Segment[] = [];
    this.watches.set(port, segments);
    return { segments: () => [...segments], stop: () => { this.watches.delete(port); } };
  }

  private feed(chunk: Buffer): void {
    this.pending = this.pending.length === 0 ? chunk : Buffer.concat([this.pending, chunk]);
    if (!this.headerRead) {
      if (this.pending.length < PCAP_HEADER) return;
      if (this.pending.readUInt32LE(0) !== 0xa1b2c3d4 || this.pending.readUInt32LE(20) !== LINKTYPE_ETHERNET) throw new Error("the capture is not a little-endian Ethernet pcap stream");
      this.pending = this.pending.subarray(PCAP_HEADER);
      this.headerRead = true;
    }
    while (this.pending.length >= RECORD_HEADER) {
      const captured = this.pending.readUInt32LE(8);
      if (this.pending.length < RECORD_HEADER + captured) return;
      const at = this.pending.readUInt32LE(0) * 1000 + this.pending.readUInt32LE(4) / 1000;
      this.packet(at, this.pending.subarray(RECORD_HEADER, RECORD_HEADER + captured));
      this.pending = this.pending.subarray(RECORD_HEADER + captured);
    }
  }

  private packet(at: number, packet: Buffer): void {
    if (packet.length < ETHERNET + 20 || packet.readUInt16BE(12) !== 0x0800) return;
    const ip = packet.subarray(ETHERNET);
    if (ip[9] !== 6) return;
    const tcp = ip.subarray((ip[0]! & 0x0f) * 4, Math.min(ip.readUInt16BE(2), ip.length));
    const sourcePort = tcp.readUInt16BE(0), destinationPort = tcp.readUInt16BE(2), seq = tcp.readUInt32BE(4), flags = tcp[13]!;
    const watched = this.watches.get(destinationPort);
    if (watched !== undefined) watched.push({ at, sourcePort, destinationPort, syn: (flags & SYN) !== 0, length: tcp.length - ((tcp[12]! >> 4) & 0x0f) * 4 });
    const key = `${sourcePort}>${destinationPort}`;
    if (flags & SYN) { this.streams.set(key, { next: (seq + 1) >>> 0, buffer: Buffer.alloc(0), mode: "head" }); return; }
    const stream = this.streams.get(key);
    if (stream === undefined) return;
    if (flags & (FIN | RST)) { this.streams.delete(key); }
    if (stream.mode === "discard") return;
    let data = tcp.subarray(((tcp[12]! >> 4) & 0x0f) * 4);
    if (data.length === 0) return;
    const offset = (seq - stream.next) | 0;
    if (offset > 0) { stream.mode = "discard"; stream.buffer = Buffer.alloc(0); this.gaps += 1; return; }
    if (offset < 0) { if (-offset >= data.length) return; data = data.subarray(-offset); }
    stream.next = (stream.next + data.length) >>> 0;
    stream.buffer = stream.buffer.length === 0 ? Buffer.from(data) : Buffer.concat([stream.buffer, data]);
    if (stream.mode === "head") this.head(stream);
    if (stream.mode === "frames") this.read(stream, at, sourcePort, destinationPort);
  }

  /** A stream is kept only when it begins with a WebSocket upgrade request or a 101 answer. */
  private head(stream: Stream): void {
    const prefix = stream.buffer.subarray(0, 16).toString("latin1");
    if (!("GET ".startsWith(prefix.slice(0, 4)) || "HTTP/1.1 101".startsWith(prefix.slice(0, 12)))) { stream.mode = "discard"; stream.buffer = Buffer.alloc(0); return; }
    const end = stream.buffer.indexOf("\r\n\r\n");
    if (end < 0) { if (stream.buffer.length > HEAD_LIMIT) { stream.mode = "discard"; stream.buffer = Buffer.alloc(0); } return; }
    const head = stream.buffer.subarray(0, end).toString("latin1");
    const upgrade = head.startsWith("HTTP/1.1 101") || (head.startsWith("GET ") && /\r\nupgrade:\s*websocket/i.test(head));
    stream.buffer = upgrade ? stream.buffer.subarray(end + 4) : Buffer.alloc(0);
    stream.mode = upgrade ? "frames" : "discard";
  }

  private read(stream: Stream, at: number, sourcePort: number, destinationPort: number): void {
    for (;;) {
      const buffer = stream.buffer;
      if (buffer.length < 2) return;
      const opcode = buffer[0]! & 0x0f, masked = (buffer[1]! & 0x80) !== 0, short = buffer[1]! & 0x7f;
      const extended = short === 126 ? 2 : short === 127 ? 8 : 0;
      if (buffer.length < 2 + extended) return;
      const length = extended === 0 ? short : extended === 2 ? buffer.readUInt16BE(2) : Number(buffer.readBigUInt64BE(2));
      const head = 2 + extended + (masked ? 4 : 0);
      if (buffer.length < head + length) return;
      const control = opcode >= OPCODE.close;
      const payload = control ? Buffer.from(buffer.subarray(head, head + length)) : Buffer.alloc(0);
      if (control && masked) for (let i = 0; i < payload.length; i++) payload[i] = payload[i]! ^ buffer[2 + extended + (i % 4)]!;
      const frame = { at, sourcePort, destinationPort, opcode, masked, payload, length };
      this.frameList.push(frame);
      appendFileSync(this.framesLog, `${new Date(at).toISOString()} ${sourcePort}>${destinationPort} opcode=${opcode} masked=${masked} length=${length}${control ? ` payload=${payload.toString("hex")}` : ""}\n`);
      stream.buffer = buffer.subarray(head + length);
    }
  }
}

/** The close code of a close frame (the first two bytes of its payload), or null without one. */
export const closeCode = (frame: ControlFrame): number | null => frame.payload.length >= 2 ? frame.payload.readUInt16BE(0) : null;

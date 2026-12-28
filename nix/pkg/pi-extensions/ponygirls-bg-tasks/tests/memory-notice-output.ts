import type { NoticeOutput } from "../src/notice-output.ts";
import type { TaskRecord } from "../src/protocol.ts";

export class MemoryNoticeOutput implements NoticeOutput {
  readonly saved = new Map<string, string>();
  readonly calls: Array<{ task: TaskRecord; signal: AbortSignal }> = [];
  readonly responses = new Map<string, Promise<string>>();
  failWrite = false;

  async claim(logPath: string): Promise<string | null> {
    if (this.saved.has(logPath)) return this.saved.get(logPath)!;
    this.saved.set(logPath, "unavailable");
    return null;
  }

  async produce(task: TaskRecord, _logPath: string, signal: AbortSignal): Promise<string> {
    this.calls.push({ task, signal });
    return this.responses.get(task.id) ?? task.label;
  }

  async keep(logPath: string, text: string, signal: AbortSignal): Promise<void> {
    signal.throwIfAborted();
    if (this.failWrite) throw new Error("offline");
    this.saved.set(logPath, text);
  }
}

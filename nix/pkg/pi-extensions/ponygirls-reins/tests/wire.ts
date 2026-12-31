import { BaboonCodecContext, decodeUeba, encodeUeba } from "@ponygirls/reins-api/BaboonSharedRuntime.js";
import { ClientFrame } from "@ponygirls/reins-api/reins/api/ClientFrame.js";
import { ServerFrame } from "@ponygirls/reins-api/reins/api/ServerFrame.js";

// The fixtures use plain records for commands and receipts; the socket gets
// the same generated binary representation as the Scala relay.
export function wire(ticket: unknown, command: unknown): Uint8Array {
  const frame = ServerFrame.jsonCodec().decode(BaboonCodecContext.Default, { Dispatch: { ticket, command } });
  return encodeUeba(ServerFrame.binCodec(), frame);
}

export function readFrame(data: Uint8Array): ClientFrame {
  return decodeUeba(ClientFrame.binCodec(), data);
}

export function receipt(data: Uint8Array): unknown {
  return ClientFrame.jsonCodec().encode(BaboonCodecContext.Default, readFrame(data));
}

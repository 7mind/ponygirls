import type { PonyEmittingBus, PonyListeningBus } from "@ponygirls/pi-ui";

/** Pi's event bus between extensions, for a hand-made `pi`: every listener of a channel hears what is emitted on it. */
export function eventBus(): PonyListeningBus & PonyEmittingBus {
  const listeners = new Map<string, Array<(data: unknown) => void>>();
  return {
    on: (channel, handler) => { listeners.set(channel, [...(listeners.get(channel) ?? []), handler]); return () => {}; },
    emit: (channel, data) => { for (const handler of listeners.get(channel) ?? []) handler(data); },
  };
}

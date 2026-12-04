import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";

/** Pi's event bus between extensions, for a hand-made `pi`: every listener of a channel hears what is emitted on it. */
export function eventBus(): ExtensionAPI["events"] {
  const listeners = new Map<string, Set<(data: unknown) => void>>();
  return {
    on: (channel, handler) => {
      const handlers = listeners.get(channel) ?? new Set();
      listeners.set(channel, handlers);
      handlers.add(handler);
      return () => { handlers.delete(handler); };
    },
    emit: (channel, data) => { for (const handler of [...(listeners.get(channel) ?? [])]) handler(data); },
  };
}

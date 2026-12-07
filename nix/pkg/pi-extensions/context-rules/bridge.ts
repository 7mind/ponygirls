import type { ContextFile, Discovery } from "./rules.ts";

export interface RootBinding { rootSessionId: string; cwd: string }
export interface Admission { grants: Discovery; mainFiles: ContextFile[] }
export interface InventoryRow {
  agentId: string;
  parentId: string | null;
  label: string;
  state: string;
  paths: string[];
  complete: boolean;
}
export interface BridgeRequest<T> extends RootBinding { respond(value: T): void }
export type AdmissionProvider = () => Admission | undefined;
export interface AdmissionRegistration extends RootBinding {
  provide: AdmissionProvider;
  respond(unregister: () => void): void;
}
export const ADMISSION_PROVIDER_CHANNEL = "ponygirls:context-junkie:admission-provider:v1";
export const INVENTORY_CHANNEL = "ponygirls:context-junkie:inventory:v1";

interface Events { emit(channel: string, data: unknown): void }
function request<T>(bus: Events, channel: string, binding: RootBinding): T | undefined {
  let reply: T | undefined;
  bus.emit(channel, { ...binding, respond: (value: T) => { reply = value; } } satisfies BridgeRequest<T>);
  return reply;
}
export function registerAdmissionProvider(bus: Events, binding: RootBinding, provide: AdmissionProvider): (() => void) | undefined {
  let unregister: (() => void) | undefined;
  bus.emit(ADMISSION_PROVIDER_CHANNEL, { ...binding, provide, respond: (value) => { unregister = value; } } satisfies AdmissionRegistration);
  return unregister;
}
export function requestInventory(bus: Events, binding: RootBinding): InventoryRow[] | undefined {
  return request(bus, INVENTORY_CHANNEL, binding);
}

import type { createEventBus } from "@earendil-works/pi-coding-agent";
import { ADMISSION_PROVIDER_CHANNEL, type AdmissionRegistration, type RootBinding } from "../../context-rules/bridge.ts";

export function observeAdmissions(bus: ReturnType<typeof createEventBus>) {
  let current: AdmissionRegistration | undefined;
  const registrations: AdmissionRegistration[] = [];
  bus.on(ADMISSION_PROVIDER_CHANNEL, value => {
    const request = value as AdmissionRegistration;
    current = request;
    registrations.push(request);
    request.respond(() => { if (current === request) current = undefined; });
  });
  return {
    registrations,
    read: ({ rootSessionId, cwd }: RootBinding) => current && current.rootSessionId === rootSessionId && current.cwd === cwd ? current.provide() : undefined,
  };
}

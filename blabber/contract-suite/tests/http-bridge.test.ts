import { bridgeProfile, openBridgeWorld } from "../src/memory/world.ts";
import { blabberClientContract } from "../src/suite/index.ts";

for (const othersDirect of ["allowed", "refused"] as const) {
  const profile = bridgeProfile(othersDirect);
  blabberClientContract(`HTTP clients against the in-memory service, othersDirect ${othersDirect}`, profile, () => openBridgeWorld(profile));
}

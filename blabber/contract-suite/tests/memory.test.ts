import { memoryProfile, openMemoryWorld } from "../src/memory/world.ts";
import { blabberClientContract } from "../src/suite/index.ts";

for (const othersDirect of ["allowed", "refused"] as const) {
  const profile = memoryProfile(othersDirect);
  blabberClientContract(`in-memory service, othersDirect ${othersDirect}`, profile, () => openMemoryWorld(profile));
}

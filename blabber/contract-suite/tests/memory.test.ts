import { openMemoryWorld } from "../src/memory/world.ts";
import { blabberClientContract } from "../src/suite/index.ts";

blabberClientContract("in-memory service, othersDirect allowed", () => openMemoryWorld("allowed"));
blabberClientContract("in-memory service, othersDirect refused", () => openMemoryWorld("refused"));

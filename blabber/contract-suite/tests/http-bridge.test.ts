import { openBridgeWorld } from "../src/memory/world.ts";
import { blabberClientContract } from "../src/suite/index.ts";

blabberClientContract("HTTP clients against the in-memory service, othersDirect allowed", () => openBridgeWorld("allowed"));
blabberClientContract("HTTP clients against the in-memory service, othersDirect refused", () => openBridgeWorld("refused"));

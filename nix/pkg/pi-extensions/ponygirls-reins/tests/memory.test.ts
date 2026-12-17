import { MemoryInboxStore } from "../../ponygirls-inbox/src/store.ts";
import { MemoryPreferences, MemoryTokenFile } from "../src/memory.ts";
import { credentialsContract, inboxContract, settingsContract } from "./contracts.ts";

inboxContract("memory", t => {
  const store = new MemoryInboxStore();
  t.after(() => store.close());
  return { reader: store, writer: store };
});
settingsContract("memory", () => ({ root: "/synthetic", files: new MemoryPreferences() }));
credentialsContract("memory", () => {
  const path = "/synthetic/token", file = new MemoryTokenFile();
  return { file, path, put: text => file.files.set(path, text) };
});

import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";

interface ProviderRequest { payload: unknown }
interface Events { on(event: "before_provider_request", handler: (event: ProviderRequest) => void): void }

/**
 * Keeps the first and the latest provider request of a session in PI_REQUEST_LOG_DIR, so that a run can be checked
 * for what its subject was sent. It registers no tool, no command and no prompt text.
 */
export default function requestLog(pi: Events): void {
  const directory = process.env.PI_REQUEST_LOG_DIR;
  if (directory === undefined || directory === "") return;
  mkdirSync(directory, { recursive: true });
  let requests = 0;
  pi.on("before_provider_request", (event) => {
    requests++;
    const text = JSON.stringify(event.payload);
    if (requests === 1) writeFileSync(join(directory, "first-request.json"), text);
    writeFileSync(join(directory, "last-request.json"), text);
    writeFileSync(join(directory, "count"), String(requests));
  });
}

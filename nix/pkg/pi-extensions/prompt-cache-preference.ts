import type { CacheRetention } from "@earendil-works/pi-ai";
import type { EventBus, ExtensionContext } from "@earendil-works/pi-coding-agent";

export const PROMPT_CACHE_PREFERENCE = "ponygirls:prompt-cache:preference:v1";
export type PromptCacheContext = Pick<ExtensionContext, "cwd" | "isProjectTrusted" | "sessionManager">;

export interface PromptCachePreferenceRequest {
  readonly provider: string;
  readonly context: PromptCacheContext;
  answer(retention: CacheRetention | undefined): void;
}

/** No answer means the policy extension is not loaded in this session. */
export function requestPromptCachePreference(bus: Pick<EventBus, "emit">, provider: string, context: PromptCacheContext): CacheRetention | undefined {
  let received = false;
  let retention: CacheRetention | undefined;
  bus.emit(PROMPT_CACHE_PREFERENCE, {
    provider, context,
    answer(value) {
      if (received) throw new Error("More than one prompt-cache preference provider answered");
      retention = value;
      received = true;
    },
  } satisfies PromptCachePreferenceRequest);
  return retention;
}

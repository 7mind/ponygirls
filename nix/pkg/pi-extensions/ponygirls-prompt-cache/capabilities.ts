import type { Api, Model } from "@earendil-works/pi-ai";

export type CacheControl = "1h" | "24h" | "30m" | "unsupported" | "unknown";
const ONE_HOUR_SECONDS = 3600;

function permitsLong(model: Model<Api>): boolean | undefined {
  const compat = model.compat;
  return compat !== undefined && "supportsLongCacheRetention" in compat ? compat.supportsLongCacheRetention : undefined;
}

/** What the adapter can request, not evidence that the remote provider honored it. */
export function cacheControl(model: Model<Api>): CacheControl {
  const compat = model.compat;
  const allowsLong = permitsLong(model);
  if (allowsLong === false) return "unsupported";
  switch (model.api) {
    case "anthropic-messages":
    case "ai-gateway-anthropic-messages":
    case "claude-code-stream-json":
      return "1h";
    case "bedrock-converse-stream":
      return model.promptCache?.long === ONE_HOUR_SECONDS ? "1h" : "unknown";
    case "openai-responses":
      if (model.baseUrl.startsWith("https://chatgpt.com/backend-api")) return "unsupported";
      if (model.provider !== "openai" && model.provider !== "ai-gateway-openai" && allowsLong !== true) return "unknown";
      return compat !== undefined && "supportsExplicitPromptCacheMode" in compat && compat.supportsExplicitPromptCacheMode === true ? "30m" : "24h";
    case "openai-completions":
      if ((compat !== undefined && "cacheControlFormat" in compat && compat.cacheControlFormat === "anthropic") ||
          (model.provider === "openrouter" && model.id.startsWith("anthropic/"))) return "1h";
      return model.provider === "openai" || allowsLong === true ? "24h" : "unknown";
    case "openai-codex-responses":
    case "azure-openai-responses":
    case "google-generative-ai":
    case "google-vertex":
    case "mistral-conversations":
      return "unsupported";
    default:
      return "unknown";
  }
}

export type ProviderControl = CacheControl | "mixed";

export function providerControl(models: readonly Model<Api>[]): ProviderControl {
  const first = models[0];
  if (first === undefined) return "unknown";
  const control = cacheControl(first);
  return models.every(model => cacheControl(model) === control) ? control : "mixed";
}

export const NO_RETENTION_CONTROL = "Retention control not supported";

export function controlLabel(control: ProviderControl): string {
  switch (control) {
    case "unsupported": return NO_RETENTION_CONTROL;
    case "unknown": return "Retention support unknown";
    case "mixed": return "Varies by model";
    default: return `Long requests ${control}`;
  }
}

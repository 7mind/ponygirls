# Prompt cache

In `/pony`, select **Prompt cache** and press Enter (or run `/prompt-cache`). The overview shows the selected provider, the current preference and its source, and what the selected adapter can request. The settings pane has a row for each available physical provider. It marks providers without retention control as not supported and distinguishes mixed or unknown support. Virtual models follow the routed provider; a router is not a separate settings row. These are descriptions of request behavior, not evidence of provider acceptance or cache hits.

Use Tab to select Session, Project or Global, Enter to choose **Long** or **Provider default**, `r` to inherit, and Ctrl-S to apply. Provider default does not disable caching. Settings are per provider ID, and Session → trusted Project → Global → managed/default resolves independently for each provider. Session changes survive reload and resume of that session, not a fork into a different session ID. Global settings are at `prompt-cache.json` in the Pi agent directory, and trusted-project settings are at `.pi/prompt-cache.json`. Both files use sparse overrides, for example:

```json
{"version":1,"providers":{"ai-gateway-anthropic":"short"}}
```

For `claude-code`, **Long** sets `CLAUDE_CODE_PROMPT_CACHE_TTL=1h` on the Claude Code process for that request. **Provider default** leaves the CLI’s own policy in place. The bridge follows the CLI’s current lifetime even when replaying earlier turns. [Claude Code’s cache controls](https://code.claude.com/docs/en/prompt-caching#choose-the-ttl-yourself) still apply: `FORCE_PROMPT_CACHING_5M=1` forces five minutes and `DISABLE_PROMPT_CACHING=1` disables caching.

Home Manager keeps `PI_CACHE_RETENTION=long` as the adapter baseline when none of these scopes supplies an override. The extension sets the typed request option before ordinary conversation requests are serialized in the patched Pi, including for the provider chosen by virtual routing. Subagents receive the governing session's preference per request (including resident workers). In-flight requests, existing cache entries, explicit request options, compaction/branch summaries, and independent SDK calls are not changed. Restart Pi to load the new package and its request hooks.

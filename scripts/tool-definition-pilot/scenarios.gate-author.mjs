export const SCENARIOS = [
  {
    id: "spawn-gated-panel-distinct",
    group: "subagents",
    tool: "spawn_agent",
    request: "Start a writer subagent to make `saveConfig` in `src/config/save.ts` write atomically: write to a temporary file in the same directory, fsync it, then rename it over `config.json`, so that an interrupted write never leaves a half-written file. Its work must pass a gate with two reviewers. The first is claude-opus-5 from anthropic with high thinking, and it judges only crash safety: whether a crash or power loss at any moment can leave `config.json` truncated or missing. The second is gpt-6.2-sol from openai-codex with low thinking, and it judges only whether the rename over an existing file also works on Windows. The gate runs one check before every review: `npm run test:config`.",
    expect: {
      "profile": { eq: "writer" },
      "message": { includes: "atomic" },
      "gate.reviewers": {
        allOf: [
          { length: 2 },
          {
            some: {
              "model.provider": { eq: "anthropic" },
              "model.id": { eq: "claude-opus-5" },
              "thinkingLevel": { eq: "high" },
              "prompt": { includes: "crash" },
            },
          },
          {
            some: {
              "model.provider": { eq: "openai-codex" },
              "model.id": { eq: "gpt-6.2-sol" },
              "thinkingLevel": { eq: "low" },
              "prompt": { includes: "Windows" },
            },
          },
        ],
      },
      "gate.checks.*.command": { includes: "npm run test:config" },
    },
    absent: ["review", "model"],
  },
  {
    id: "late-gate-limits",
    group: "subagents",
    tool: "manage_gate",
    prelude: {
      request: "Start a writer subagent to fix the paging bug in `list_invoices` in `billing/api/invoices.py`: when the number of invoices is an exact multiple of the page size, it returns one extra, empty page. Its work must pass a gate with one reviewer: gemini-3-pro from google with medium thinking, judging whether the fix is right at the boundaries (no invoices, exactly one full page, an exact multiple of the page size). The gate runs one check before every review: `pytest tests/billing/test_invoices.py -q`.",
      tool: "spawn_agent",
      agentId: "3f8a1c62-5d0e-4b7a-9c14-e2a6d07b8f35",
      taskRunId: "b17e9d40-6a2c-4f83-8d5b-0c4e7a91f6d2",
      declares: ["manage_gate"],
      expect: {
        "profile": { eq: "writer" },
        "gate.reviewers": { length: 1 },
      },
    },
    request: "I've changed my mind about the review rounds for that run: its gate should allow up to 5 rounds, not the default 3.",
    expect: {
      "action": { eq: "set_limits" },
      "target": { eq: "b17e9d40-6a2c-4f83-8d5b-0c4e7a91f6d2" },
      "max_rounds": { eq: 5 },
    },
    absent: ["gate", "candidate_id", "review_id", "reason"],
  },
  {
    id: "late-gate-retry",
    group: "subagents",
    tool: "manage_gate",
    prelude: {
      request: "Start a writer subagent to add deduplication to the webhook receiver in `internal/webhook/receiver.go`: a delivery whose `X-Delivery-Id` header was already handled in the last 24 hours must be answered with 200 and not handled again. Its work must pass a gate with one reviewer: claude-opus-5 from anthropic with high thinking, judging whether two simultaneous deliveries with the same id can both be handled. The gate runs one check before every review: `go test -race ./internal/webhook/...`.",
      tool: "spawn_agent",
      agentId: "9a4d2e71-c85b-4036-b1f7-5e8c0d3a6b94",
      taskRunId: "e06c5b3f-1d94-4a7e-a2c8-7f3b9e0d1c56",
      declares: ["manage_gate"],
      expect: {
        "profile": { eq: "writer" },
        "gate.reviewers": { length: 1 },
      },
    },
    request: "Run e06c5b3f-1d94-4a7e-a2c8-7f3b9e0d1c56 has ended at its review limit without approval. Have its candidate 58d1f0a7-b3e6-4c29-9f40-a1c7e5d2b863 reviewed again under the same gate as before, with nothing about the gate changed.",
    expect: {
      "action": { eq: "retry_review" },
      "target": { eq: "e06c5b3f-1d94-4a7e-a2c8-7f3b9e0d1c56" },
      "candidate_id": { eq: "58d1f0a7-b3e6-4c29-9f40-a1c7e5d2b863" },
    },
    absent: ["gate", "review_id", "reason", "max_rounds"],
  },
];

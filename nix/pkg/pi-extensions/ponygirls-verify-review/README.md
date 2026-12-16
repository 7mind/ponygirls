# Verify & review

`verify_review` runs a suite, any missing checks and one or two read-only model reviews on a **single Git change**. The author still resolves the findings and decides what to submit. A pass records evidence for the supplied contract and files; it does not prove correctness, replace repository gates, approve an MR or publish anything.

The extension is loaded by the Pi Home Manager profile. The switch is **on** unless overridden. The tool is offered on GPT Sol (OpenAI or Codex) and Claude Fable (Anthropic or the configured AI Gateway) with the Bash tool active. Other models keep the manual workflow. Nothing runs at startup.

Open **/pony → Verify & review → Enter**, or `/verify-review settings`. Choose the session, trusted project or global scope with Tab, toggle with Space, inherit with `r`, save with Ctrl+S or discard with Escape. The precedence is current session, trusted `.pi/verify-review.json`, global `<agent-dir>/verify-review.json`, built-in default. A saved change applies to the current session without reloading. The row shows the last outcome, not the validity of that evidence on the current checkout.

## Using the tool

After reproducing the original failure and making a repair, supply one question and the plan. For example, in a repository with these test commands:

```json
{
  "risk": "Can a denied request consume the client's remaining allowance?",
  "plan": {
    "requirements": "Owner: count accepted requests only. A rejection must not change the remaining allowance. Existing client IDs must remain valid.",
    "files": ["src/limits.ts", "src/client.ts", "tests/limits.test.ts"],
    "suite": "npm test",
    "cases": [
      {"id":"admit", "command":"npm run test:admission"},
      {"id":"repeat", "command":"npm run test:repeat"},
      {"id":"deny", "command":"npm run test:denial"}
    ],
    "second": true
  }
}
```

- Use a dedicated checkout with a commit. `worktree` defaults to the session directory and must be a Git root. `base` is a full commit ID (defaults to the starting HEAD); supply it for a committed change. Include all changed and non-ignored untracked paths, plus relevant unchanged callers. Split large changes or use ordinary review. The limit is 32 named files and 192 KiB total encoded diff and file data. Binary files, symlinks, missing inputs, conflicts and incomplete snapshots are refused.
- Include the binding user requirements and all applicable instructions, with sources. The reviewer receives **the named files and diff** through the selected model provider. Use the same sharing and command authority as for manual review. Do not include secrets or unrelated files. Filename checks are not a secret scanner. There is no automatic project command discovery or sandbox. `bash` calls use Pi's validation, hooks and permissions.
- Specify 1–16 distinct case IDs. The suite and each case must return a nonzero exit status on failure. Only an exact `VERIFY_REVIEW_PASS <id>` line from a successful, untruncated suite credits a case. Emit it from a trusted runner **after** the case really passed, never from test inputs or the agent's wrapper. Ordinary suites need no markers: the tool just runs the additional case commands. Each command has a ten-minute limit.
- Checks and reviewer decisions expire on edit. The helper snapshots HEAD, the base, paths, modes, diff and current content and checks for drift between steps. This is not a filesystem lock: use a single writer, stable dependencies and test commands that leave the checkout unchanged. Git-ignored inputs and external state are not certified. Use manual validation for generated inputs, unsupported repositories or changes too large to inspect completely.
- The primary gets the task requirements, revision and risk question. The extension sends every reviewer the standing rubric and the passing checks and case IDs for that revision and contract. It does not forward the shell commands, raw logs or another reviewer's verdict. Do not copy those into the requirements. On corrections pass `{"risk":"How does the corrected branch handle retries?", "followUp":"<receipt ID>"}`. This repeats the checks and provides the primary's earlier public findings and candidates. A required second review gets a separate fresh request without the primary's verdict. Each reviewer uses the same model as the author at high effort, with no executable tools, one structured verdict and a three-minute deadline. Pi records reviewer usage separately, once per response. No review can modify the workspace.
- Follow-ups are scoped to the most recent plan in the current agent run. A new task, model change, disabled switch, reload or session navigation drops that state. Changed requirements need a new plan. Never start over to evade a blocker. After three primary rounds, narrow the change or escalate unresolved findings to the owner. Missing evidence, failed commands and unclear decisions block; inspect the receipt before any handoff.

## Verification

`nix build --no-link .#checks.x86_64-linux.ponygirls-verify-review .#checks.x86_64-linux.ponygirls-pony` type-checks the code, exercises the coordinator against memory and real Git/Bash, and loads the packaged extension into a real SDK session with a scripted provider. No credentials or live inference are needed. The settings and tool are independent of the existing subagent gate, which can run a repair loop; this tool cannot.

# Flake input overrides

A consumer flake pins each input in `flake.lock`. To test the consumer against
a provider change, do not push the provider and re-lock the consumer:
`--override-input` replaces one input for one command. Nothing is written and
nothing leaves the machine. Publishing comes afterwards, provider first.

Behaviour below was observed with Nix 2.36; check `nix --version` and recheck
anything that matters on a much older Nix.

## 1. The command

```bash
nix flake check --no-build --override-input provider git+file:///abs/path/provider
nix build .#checks.x86_64-linux.some-check --override-input provider git+file:///abs/path/provider
nix eval .#some.attribute --override-input provider git+file:///abs/path/provider
```

- Every command that takes a flake reference accepts the flag. The input name
  is the consumer's name for it (`inputs.<name>` in its `flake.nix`).
- It implies `--no-write-lock-file`. Stderr shows the swap, which is the
  record of what was tested:

  ```text
  warning: not writing modified lock file of flake 'git+file:///abs/path/consumer':
  • Updated input 'provider':
      'github:owner/provider/<locked rev>?narHash=…' (2026-12-12)
    → 'git+file:///abs/path/provider?ref=refs/heads/main&rev=<HEAD rev>' (2026-12-13)
  ```

- Give the flag on every command. A command without it evaluates the locked
  revision without any notice.
- Several inputs: repeat the flag. An input of an input:
  `--override-input middle/provider URL` (the path follows input names
  through the lock). Inputs that `follows` the overridden one see the
  override too.

## 2. The reference

| Reference | What is tested |
|---|---|
| `git+file:///abs/checkout`, clean | its HEAD commit; the swap line shows `?ref=…&rev=…` |
| `git+file:///abs/checkout`, dirty | its working tree: tracked files, modified or not; `warning: Git tree … is dirty`; no `rev` in the swap line |
| `git+file:///abs/checkout?rev=<commit>` | exactly that commit, whatever the working tree holds |
| `git+file:///abs/checkout?ref=<branch>` | that branch's tip, without checking it out |
| `git+file:///abs/worktree` | a linked worktree, like a checkout |
| `…?dir=<subdir>`, `…?submodules=1` | a flake in a subdirectory; a tree with submodules |
| `path:/abs/dir` | a directory that is not a git checkout, copied whole |

- Untracked files do not exist for `git+file`: `error: Path '…' in the
  repository "…" is not tracked by Git`. Run `git add -N <file>` (intent to
  add) in whichever checkout has the new file, provider or consumer.
- Do not use `path:` for a git checkout. It copies `.git` and every untracked
  file, and it can fail on what is there:
  `error: file '/fsmonitor--daemon.ipc' has an unsupported type`.
- For evidence that someone will cite, test a commit (a clean checkout or
  `?rev=`). A dirty tree can change between two commands.

## 3. Keep the lock and the remote clean

- A local reference must never reach `flake.lock` or `flake.nix`: no other
  machine and no CI can fetch it. `nix flake lock --override-input …` writes
  the override into the lock (observed despite its help text). Never run
  `nix flake lock` or `nix flake update` with a local reference.
- Before committing the consumer: `git diff --exit-code flake.lock`.
- Do not push to test. The override replaces the round trip of push, re-lock,
  test, and push a fix.
- Building with an override is fine. Activating a host or home from one
  deploys a closure that nobody can rebuild from the published repositories:
  build with the override, activate after publishing.

## 4. Prove what you tested

- Read the swap line, or evaluate a sentinel that exists only in the change
  (a new attribute, a new option's default). Without the override the
  sentinel is missing.
- To show that a change is inert (a feature that is switched off, a
  refactor), compare the derivation paths of everything that deploys,
  between the base and the change, with the same overrides. Equal paths mean
  equal builds:

  ```bash
  drvs='hs: builtins.mapAttrs (_: h: h.activationPackage.drvPath) hs'
  for tree in /abs/consumer /abs/consumer-worktree; do
    nix eval --json "git+file://$tree#homeConfigurations" --apply "$drvs" \
      --override-input provider git+file:///abs/provider > "$(basename "$tree").json"
  done
  diff <(jq -S . consumer.json) <(jq -S . consumer-worktree.json)
  ```

  Use `config.system.build.toplevel.drvPath` for `nixosConfigurations`, and
  `drvPath` for packages and checks.
- A failure under an override is evidence about that combination only. When
  the override moves a widely followed input (such as nixpkgs), compare with
  the base under the same override before blaming the change.

## 5. A consumer change that needs an unpublished provider change

- Until the provider is published and the consumer's lock updated, the
  consumer evaluates only with the override. In NixOS and Home Manager
  modules, defining an option that the provider does not declare yet fails
  even inside `mkIf false` (``The option `…' does not exist``): switching the
  feature off does not help.
- Commit both. Verify the consumer with the override. Then publish in order:
  1. push the provider;
  2. in the consumer, `nix flake update <input>`, then run its checks again
     without the override (a rebase before the push can change the commit);
  3. push the consumer.
- Wrappers that call `nix` themselves (setup scripts, deploy tools) do not see
  your flags unless they forward them. Test their targets directly, or after
  the lock update.
- If someone else publishes, hand over: the provider commit that was tested,
  the overrides used, and the order. Until step 2, the consumer fails without
  the override; say so.
- Where the workspace uses Flurry, it performs this order: it publishes
  providers, then updates and checks the consumers' locks.

## 6. Report

Name the consumer commit or tree, each override (input, reference, resolved
`rev` or "dirty"), the commands run and their results, and that `flake.lock`
is unchanged. List what remains to publish, and in which order.

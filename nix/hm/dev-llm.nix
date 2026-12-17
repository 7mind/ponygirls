# Portable home-manager module for the LLM coding-agent harnesses (Claude Code,
# Codex, Pi, Antigravity CLI) plus the shared asset-bundle / MCP infrastructure and the
# bubblewrap `yolo` sandbox. It can be consumed without CQ through
# `inputs.ponygirls.homeManagerModules.dev-llm`.
#
# This file is a thin aggregator: the implementation is split across focused
# sibling modules, all sharing the `smind.hm.dev.llm.*` option namespace —
#
#   tools.nix   reusable shared infrastructure: the master `enable` switch, the
#               asset-bundle merge + `merged.*` views, the `programs.mcp`
#               registry, and the common host packages. (needs inputs + self)
#   claude.nix  Claude Code configuration (programs.claude-code).
#   codex.nix   Codex configuration (programs.codex).
#   notify.nix  Matrix notifications for Claude/Codex/Pi (smind.hm.dev.llm.notify).
#   pi.nix      Pi configuration (programs.pi); also carries the in-flake
#               programs.pi module definition (shared factory + Pi options).
#   podman.nix  NixOS-provided restricted rootless-Podman socket wiring.
#   yolo.nix    the bubblewrap `yolo` sandbox wrapper + its options. (needs inputs)
#
# Curried only over this flake's own inputs. Downstream integrations compose
# this module and configure its public Home Manager options.
{ inputs }:
{
  imports = [
    (import ./tools.nix { inherit inputs; })
    (import ./claude.nix { inherit inputs; })
    ./codex.nix
    ./agy.nix
    ./notify.nix
    ./pi.nix
    (import ./yolo.nix { inherit inputs; })
    ./podman.nix
    ./crawl4ai.nix
    ./atlassian.nix
    # Haystack memory client (Step 9): same aggregation, no extra toggle.
    # It self-enables only when fully resolvable (NixOS mapping or explicit
    # standalone options); otherwise it contributes nothing.
    ./haystack.nix
    # manure hosting client: same aggregation, no extra toggle.
    # It self-enables only when fully resolvable (url + tokenFile);
    # otherwise it contributes nothing.
    ./manure.nix
    # Session collection remains explicitly opt-in, independently of MCP access.
    ./chronicle.nix
    # Blabber connection defaults for Pi's extension: explicitly opt-in.
    ./blabber.nix
    ./reins.nix
  ];
}

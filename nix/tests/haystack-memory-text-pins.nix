# The texts of phase 0 for Haystack, pinned by SHA-256: the AGENTS.md section, the line Pi lists the server by, the
# skills, and the section "Memory across sessions" of Pi's operating manual.
#
# The values are those the pilot of scripts/haystack-memory-pilot ran with. They are updated only together with
# scripts/haystack-memory-pilot/README.md: a text that differs from the one a session was measured with makes the
# pilot's numbers development numbers (its protocol, item 5), and the README is where that is recorded.
{ pkgs }:
let
  lib = pkgs.lib;
  sha256 = builtins.hashString "sha256";
  skillsDirectory = ../hm/haystack/skills;
  manualSection = "Memory across sessions";
  manualHeadingMark = "## ";
  # A section of the manual: its heading line and the lines up to the blank line before the next heading.
  sectionsNamed = heading: lib.filter (lib.hasPrefix "${heading}\n")
    (lib.splitString "\n${manualHeadingMark}" (builtins.readFile ../pkg/llm-contexts/pi-context.md));
  pinned = {
    "nix/hm/haystack/context.md" = "a531e50fba8b0aa44d1b92abae3ee0ff60654e02a73e979590141e268827689c";
    "nix/hm/haystack/listing.txt" = "bf596d35ec26f42039ac7d31de975ba99f3e5a6f0771e2f83cc1b9ea911ef531";
    "nix/hm/haystack/skills/haystack-github-accounting.md" = "cacb7df48376d6820d1fec151f7aec81f2bf0e5b503208fa3c1c2903ec8a05d7";
    "nix/hm/haystack/skills/haystack-skill-drafts.md" = "b445834b5ecf8e283ed413685bf40190f3b9894814f20082709dba86b0d29554";
    "nix/hm/haystack/skills/haystack.md" = "953002dc53737a20df1bd7cf05be2f1f2b284b96a1ff90b10892fc51765346e9";
    "nix/pkg/llm-contexts/pi-context.md, section \"${manualSection}\"" = "565f80eddd581a99f15671a7cfb27868d7e6a202d70d48867c3adbde16d22338";
  };
  # Every file of the skills directory is hashed, so that one added there cannot ship unpinned.
  actual = {
    "nix/hm/haystack/context.md" = sha256 (builtins.readFile ../hm/haystack/context.md);
    "nix/hm/haystack/listing.txt" = sha256 (builtins.readFile ../hm/haystack/listing.txt);
    "nix/pkg/llm-contexts/pi-context.md, section \"${manualSection}\"" =
      sha256 (manualHeadingMark + lib.head (sectionsNamed manualSection));
  } // lib.mapAttrs'
    (file: _: lib.nameValuePair "nix/hm/haystack/skills/${file}" (sha256 (builtins.readFile (skillsDirectory + "/${file}"))))
    (builtins.readDir skillsDirectory);
  differing = lib.filter (name: (pinned.${name} or null) != (actual.${name} or null))
    (lib.unique (builtins.attrNames pinned ++ builtins.attrNames actual));
in
assert lib.assertMsg (builtins.length (sectionsNamed manualSection) == 1)
  "nix/pkg/llm-contexts/pi-context.md must have exactly one section \"${manualSection}\"";
assert lib.assertMsg (differing == [ ])
  "texts that differ from the ones the Haystack memory pilot ran with (update the pins together with scripts/haystack-memory-pilot/README.md): ${lib.concatStringsSep "; " differing}";
pkgs.runCommandLocal "haystack-memory-text-pins-test" { } "touch $out"

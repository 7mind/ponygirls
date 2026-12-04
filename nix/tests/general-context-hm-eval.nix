{ pkgs, nixpkgs, inputs }:
let
  lib = nixpkgs.lib;
  evaluateLLM = settings: (lib.evalModules {
    specialArgs = { inherit pkgs inputs; };
    modules = [
      (import ../hm/tools.nix { inherit inputs; })
      (import ../hm/claude.nix { inherit inputs; })
      ../hm/codex.nix
      ../hm/pi.nix
      ({ lib, ... }: {
        options.assertions = lib.mkOption { type = lib.types.listOf lib.types.attrs; default = [ ]; };
        options.programs.mcp = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.programs.claude-code = lib.genAttrs
          [ "enable" "enableMcpIntegration" "skills" "context" "package" "plugins" "settings" ]
          (_: lib.mkOption { type = lib.types.anything; }) // {
            finalPackage = lib.mkOption {
              type = lib.types.package;
              default = pkgs.hello;
            };
          };
        options.smind.hm.dev.llm.yolo.configureDefaultProfile = lib.mkOption {
          type = lib.types.bool;
          default = true;
        };
        options.programs.codex = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.home.packages = lib.mkOption { type = lib.types.listOf lib.types.package; default = [ ]; };
        options.home.file = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.home.sessionVariables = lib.mkOption { type = lib.types.attrsOf lib.types.str; default = { }; };
        options.home.username = lib.mkOption { type = lib.types.str; default = "alice"; };
        options.home.homeDirectory = lib.mkOption { type = lib.types.str; default = "/home/alice"; };
        options.xdg.stateHome = lib.mkOption { type = lib.types.str; default = "/home/alice/.local/state"; };
        options.xdg.configHome = lib.mkOption { type = lib.types.str; default = "/home/alice/.config"; };
      })
      {
        smind.hm.dev.llm = {
          enable = true;
          assetBundles = [ { context = [ "integration guidance" ]; } ];
          memorySections = lib.mkAfter [ "Kai's instructions" ];
          extraSkills.sentinel = "sentinel skill";
        } // settings;
      }
    ];
  }).config;
  evaluate = settings: evaluateLLM { generalContext = settings; };
  defaults = evaluate { };
  policyConfigs = lib.genAttrs [ "no-commits" "commit-by-default" ]
    (commitPolicy: {
      enabled = evaluateLLM { inherit commitPolicy; };
      disabled = evaluateLLM { inherit commitPolicy; generalContext.enable = false; };
    });
  worktrees = evaluateLLM { worktrees.enable = true; };
  worktreesWithoutGeneral = evaluateLLM {
    worktrees.enable = true;
    generalContext.enable = false;
  };
  worktreeConfigs = [ worktrees worktreesWithoutGeneral ];
  antiWalls = evaluateLLM { antiWallsOfText.enable = true; };
  simpleLanguageConfigs = lib.genList (i: evaluateLLM {
    antiWallsOfText.enable = true;
    useSimpleLanguage = {
      enable = true;
      summaryResponses = lib.mod i 2 == 1;
      diffResponses = i >= 2;
    };
  }) 4;
  invalidPolicy = evaluateLLM { commitPolicy = "commit-everything"; };
  # What the anti-walls option, the response style and its two flags add, read from the merged texts.
  antiWallsText = lib.removeSuffix "\n\n${memory defaults}" (memory antiWalls);
  responseStyles = map (cfg:
    lib.removeSuffix "\n\n${memory disabled}" (lib.removePrefix "${antiWallsText}\n\n${general}\n\n" (memory cfg))
  ) simpleLanguageConfigs;
  simpleLanguageText = builtins.head responseStyles;
  summaryText = lib.removePrefix simpleLanguageText (builtins.elemAt responseStyles 1);
  diffText = lib.removePrefix simpleLanguageText (builtins.elemAt responseStyles 2);
  disabled = evaluate { enable = false; };
  withoutHammer = evaluate { sections.hammer-mode.enable = false; };
  withoutCodeNavigation = evaluate { sections.code-navigation.enable = false; };
  replaced = evaluate { sections.hammer-mode.text = "Kai's replacement"; };
  reordered = evaluate { sections.tools.order = 0; };
  tied = evaluate {
    sections.hammer-mode.order = 0;
    sections.core-principles.order = 0;
  };
  customPreamble = evaluate { preamble = "Kai's guidelines"; };
  allDisabled = evaluate {
    sections = lib.genAttrs (builtins.attrNames defaults.smind.hm.dev.llm.generalContext.sections)
      (_: { enable = false; });
  };
  misspelled = evaluate { sections.hamer-mode.enable = false; };
  withoutAbrasiveLanguage = evaluate {
    sections.hammer-mode.rules.abrasive-language.enable = false;
  };
  withoutSycophancyRules = evaluate {
    sections.hammer-mode.rules.anti-sycophancy.enable = false;
  };
  withoutReproduction = evaluate {
    sections.core-principles.rules.reproduction-first.enable = false;
    sections.goal-driven-execution.rules.reproduction-first.enable = false;
    sections.reproduction-discipline.enable = false;
  };
  withoutDesign = evaluate { sections.think-before-coding.enable = false; };
  overriddenRules = evaluate {
    sections.hammer-mode = {
      text = "Kai's complete section";
      rules.abrasive-language.enable = false;
    };
  };
  misspelledRule = evaluate { sections.tools.rules.nix-store-travresal.enable = false; };
  allHammerRulesDisabled = evaluate {
    sections.hammer-mode.rules = lib.genAttrs
      (builtins.attrNames defaults.smind.hm.dev.llm.generalContext.sections.hammer-mode.rules)
      (_: { enable = false; });
  };
  parentDisabled = evaluate {
    sections.hammer-mode = {
      enable = false;
      rules.anti-sycophancy.enable = true;
    };
  };
  contexts = pkgs.callPackage ../pkg/llm-contexts/default.nix { };
  worktreeText = builtins.readFile ../pkg/llm-contexts/worktree-workflow.md;
  general = builtins.head defaults.smind.hm.dev.llm.memorySections;
  memory = cfg: cfg.smind.hm.dev.llm.merged.memoryText;
  present = cfg: fragment: lib.hasInfix fragment.text (memory cfg);
  ruleOff = section: rule: cfg:
    let fragments = lib.partition (fragment: fragment.rule == rule) contexts.sections.${section}.fragments;
    in !(lib.any (present cfg) fragments.right) && lib.all (present cfg) fragments.wrong;
  before = first: second: text:
    builtins.match ".*${lib.escapeRegex first}.*${lib.escapeRegex second}.*" text != null;
in
assert general == contexts.general;
assert !(lib.hasInfix contexts.sections.code-navigation.text (memory withoutCodeNavigation));
assert lib.hasInfix contexts.sections.tools.text (memory withoutCodeNavigation);
assert defaults.programs.pi.appendSystemPrompt == contexts.pi;
assert defaults.home.file."${defaults.programs.pi.configDir}/APPEND_SYSTEM.md".text == contexts.pi;
assert lib.all (cfg:
  lib.hasInfix worktreeText (memory cfg)
  && lib.hasInfix "integration guidance" (memory cfg)
  && lib.hasInfix "Kai's instructions" (memory cfg)
) worktreeConfigs;
assert !(lib.hasInfix contexts.preamble (memory worktreesWithoutGeneral));
assert !(builtins.elem "" [ antiWallsText simpleLanguageText summaryText diffText ]);
assert memory antiWalls == "${antiWallsText}\n\n" + memory defaults;
assert map memory simpleLanguageConfigs == map (extra:
  "${antiWallsText}\n\n${general}\n\n${simpleLanguageText}${extra}\n\nintegration guidance\n\nKai's instructions"
) [ "" summaryText diffText (summaryText + diffText) ];
assert memory defaults == general + "\n\nintegration guidance\n\nKai's instructions";
assert memory disabled == "integration guidance\n\nKai's instructions";
assert lib.all (configs:
  lib.hasSuffix "\n\n${memory disabled}" (memory configs.disabled)
  && memory configs.enabled == general + "\n\n" + memory configs.disabled
) (lib.attrValues policyConfigs);
assert memory policyConfigs.no-commits.disabled != memory policyConfigs.commit-by-default.disabled;
assert !(builtins.tryEval (memory invalidPolicy)).success;
assert disabled.smind.hm.dev.llm.merged.skills == defaults.smind.hm.dev.llm.merged.skills;
assert disabled.smind.hm.dev.llm.merged.skills.sentinel == "sentinel skill";
assert !(lib.hasInfix contexts.sections.hammer-mode.text (memory withoutHammer));
assert lib.hasInfix contexts.sections.core-principles.text (memory withoutHammer);
assert lib.hasInfix "integration guidance" (memory withoutHammer);
assert !(lib.hasInfix contexts.sections.hammer-mode.text (memory replaced));
assert lib.hasInfix "Kai's replacement" (memory replaced);
assert before contexts.sections.tools.text contexts.sections.hammer-mode.text (memory reordered);
assert before contexts.sections.core-principles.text contexts.sections.hammer-mode.text (memory tied);
assert lib.hasPrefix ("Kai's guidelines\n\n" + contexts.sections.hammer-mode.text) (memory customPreamble);
assert !(lib.hasInfix contexts.preamble (memory customPreamble));
assert !(lib.hasInfix "## " (memory allDisabled));
assert !(builtins.tryEval (memory misspelled)).success;
assert ruleOff "hammer-mode" "abrasive-language" withoutAbrasiveLanguage;
assert ruleOff "hammer-mode" "anti-sycophancy" withoutSycophancyRules;
assert ruleOff "core-principles" "reproduction-first" withoutReproduction;
assert ruleOff "goal-driven-execution" "reproduction-first" withoutReproduction;
assert !(lib.hasInfix contexts.sections.reproduction-discipline.text (memory withoutReproduction));
assert !(lib.hasInfix contexts.sections.think-before-coding.text (memory withoutDesign));
assert lib.hasInfix contexts.sections.simplicity-first.text (memory withoutDesign);
assert lib.hasInfix contexts.sections.reproduction-discipline.text (memory withoutDesign);
assert lib.hasInfix "Kai's complete section" (memory overriddenRules);
assert !(lib.any (present overriddenRules) contexts.sections.hammer-mode.fragments);
assert !(builtins.tryEval (memory misspelledRule)).success;
assert allHammerRulesDisabled.smind.hm.dev.llm.generalContext.sections.hammer-mode.text == contexts.sections.hammer-mode.heading;
assert memory parentDisabled == memory withoutHammer;
assert lib.all (cfg:
  cfg.programs.claude-code.context == memory cfg
  && cfg.programs.codex.context == memory cfg
  && cfg.programs.pi.context == memory cfg
) ([ defaults disabled withoutHammer replaced reordered withoutAbrasiveLanguage withoutReproduction withoutDesign ]
  ++ worktreeConfigs
  ++ [ antiWalls ] ++ simpleLanguageConfigs
  ++ lib.concatMap (configs: [ configs.enabled configs.disabled ]) (lib.attrValues policyConfigs));
pkgs.runCommandLocal "general-context-hm-eval-test" { } "touch $out"

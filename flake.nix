{
  description = "Pi, Codex, Claude Code, and yolo coding-agent environment";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
    flake-utils.url = "github:numtide/flake-utils";
    squish = {
      url = "github:7mind/squish-find-the-brains/main";
      inputs.nixpkgs.follows = "nixpkgs";
      inputs.flake-utils.follows = "flake-utils";
    };
    codegraph = {
      url = "github:colbymchenry/codegraph";
      flake = false;
    };
    crawl4ai = {
      url = "github:unclecode/crawl4ai/v0.9.7";
      flake = false;
    };
    openai-codex-plugin = {
      url = "github:openai/codex-plugin-cc";
      flake = false;
    };
    claude-code-sandbox = {
      url = "github:neko-kai/claude-code-sandbox";
      inputs.nixpkgs.follows = "nixpkgs";
    };
  };

  outputs = inputs@{ self, nixpkgs, flake-utils, ... }:
    (flake-utils.lib.eachSystem [ "x86_64-linux" "aarch64-darwin" ] (system:
      let
        pkgs = import nixpkgs { inherit system; config.allowUnfree = true; };
        # The parts of both transfer-pair lanes (nix/tests/jvm-suites.nix): the exported checks and the Chronicle verify farm take this one set.
        chroniclePairParts = pkgs.lib.optionalAttrs pkgs.stdenv.hostPlatform.isLinux
          (import ./nix/tests/jvm-suites.nix { inherit pkgs; squishLib = inputs.squish.lib; }).chronicle-pair-parts;
        skills = pkgs.callPackage ./nix/pkg/llm-skills/default.nix { };
        contexts = pkgs.callPackage ./nix/pkg/llm-contexts/default.nix { };
        chronicleTools = pkgs.callPackage ./nix/pkg/chronicle/toolchain.nix { };
        checkContextExtension = name: peer: pkgs.runCommand "${name}-test" {
          nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.git pkgs.bubblewrap ];
          PI_SUBAGENTS_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
          PI_BIN = "${self.packages.${system}.pi-coding-agent}/bin/pi";
          PI_OFFLINE = "1";
          PI_TELEMETRY = "0";
        } ''
          cp -r ${self.packages.${system}.ponygirls-pi-extensions} pi-extensions
          chmod -R u+w pi-extensions
          cd pi-extensions
          mkdir -p node_modules/@earendil-works
          ln -s "$PI_SUBAGENTS_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
          for pkg in pi-tui pi-ai pi-agent-core; do
            ln -s "$PI_SUBAGENTS_SDK_ROOT/node_modules/@earendil-works/$pkg" node_modules/@earendil-works/$pkg
          done
          for pkg in typebox @types; do
            ln -s "$PI_SUBAGENTS_SDK_ROOT/node_modules/$pkg" node_modules/$pkg
          done
          rm -r ${peer}
          cd ${name}
          tsc -p tsconfig.json
          node --test tests/*.test.ts
          ${pkgs.lib.optionalString (name == "ponygirls-context-junkie") ''
            cp -r ${self.packages.${system}.ponygirls-pi-extensions}/${peer} ..
            tsc -p integration/tsconfig.json
            node --test integration/*.test.ts
          ''}
          touch $out
        '';
      in
      {
        devShells.reins = pkgs.mkShell {
          packages = [ chronicleTools.graal chronicleTools.baboon chronicleTools.sbt chronicleTools.postgres
            pkgs.go_1_27 pkgs.nodejs_24 pkgs.typescript pkgs.git pkgs.python3 ];
          JAVA_HOME = chronicleTools.graal.home;
          BABOON = "${chronicleTools.baboon}/bin/baboon";
          PG_BIN = "${chronicleTools.postgres}/bin";
          PI_MONOREPO_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
          PI_REINS_EXTENSIONS = self.packages.${system}.ponygirls-pi-extensions;
          PLAYWRIGHT_BROWSERS_PATH = "${pkgs.playwright-driver.browsers}";
          PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD = "1";
        };
        # One pinned JVM/toolchain environment for all common-build modules.
        devShells.backend = self.devShells.${system}.chronicle.overrideAttrs (old:
          pkgs.lib.optionalAttrs pkgs.stdenv.hostPlatform.isLinux {
            nativeBuildInputs = old.nativeBuildInputs ++ [ pkgs.bubblewrap pkgs.ripgrep pkgs.fd pkgs.findutils pkgs.gnugrep ];
            PI_MONOREPO_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            RITES_NODE = "${pkgs.nodejs_24}/bin/node";
            RITES_BWRAP = "${pkgs.bubblewrap}/bin/bwrap";
            RITES_CA_BUNDLE = "${pkgs.cacert}/etc/ssl/certs/ca-bundle.crt";
            RITES_TOOLCHAIN_PATH = pkgs.lib.makeBinPath [ pkgs.nodejs_24 pkgs.bash pkgs.git pkgs.ripgrep pkgs.fd pkgs.coreutils pkgs.findutils pkgs.gnugrep ];
            MANURE_POSIX_LIBRARY = "${(pkgs.callPackage ./nix/pkg/manure/posix.nix { }).shared}/lib/libmanure_posix.so";
            MANURE_POSIX_STATIC = "${(pkgs.callPackage ./nix/pkg/manure/posix.nix { }).static}/lib";
          });
        devShells.chronicle = pkgs.mkShell ({
          packages = [ chronicleTools.graal chronicleTools.baboon chronicleTools.sbt chronicleTools.postgres pkgs.nodejs_24 pkgs.python3 pkgs.git pkgs.pkg-config pkgs.zlib pkgs.openssl pkgs.stdenv.cc
            # `pdftotext` for manure/tests/browser/editable.mjs and viewers.mjs when they run in this shell; the manure-native check has it.
            pkgs.poppler-utils ]
            # `unshare` and `ip` for the network namespaces of chronicle/web/tests-browser/run-all.mjs (CHRONICLE_BROWSER_NETNS).
            ++ pkgs.lib.optionals pkgs.stdenv.hostPlatform.isLinux [ pkgs.util-linux pkgs.iproute2 ];
          JAVA_HOME = chronicleTools.graal.home;
          GRAALVM_HOME = chronicleTools.graal.home;
          CHRONICLE_NATIVE_IMAGE_FLAGS = pkgs.lib.concatStringsSep " " chronicleTools.nativeImageFlags;
          SBT_LAUNCH_JAR = chronicleTools.launcher;
          SBT_JAVA_OPTS = "-Dsbt.override.build.repos=true -Dsbt.repository.config=${chronicleTools.repositories}";
          PG_BIN = "${chronicleTools.postgres}/bin";
          POSTGRES_HOME = chronicleTools.postgres;
          BABOON = "${chronicleTools.baboon}/bin/baboon";
          PLAYWRIGHT_BROWSERS_PATH = "${pkgs.playwright-driver.browsers}";
          PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD = "1";
          FONTCONFIG_FILE = pkgs.makeFontsConf { fontDirectories = [ pkgs.dejavu_fonts ]; };
        } // pkgs.lib.optionalAttrs pkgs.stdenv.hostPlatform.isLinux {
          # The server nix/tests/with-owned-clickhouse.py owns for the suites of shared/clickhouse-runtime.
          CLICKHOUSE_BIN = "${pkgs.clickhouse}/bin/clickhouse";
          # The server nix/tests/with-owned-mongodb.py owns for the suites of shared/mongodb-runtime and of the storages on it.
          MONGODB_BIN = "${pkgs.mongodb-ce}/bin/mongod";
          # What nix/tests/with-power-loss-clickhouse.py needs besides the server (the engine's power-loss acceptance, on demand).
          PONYGIRLS_POWER_LOSS_TOOLS = "${import ./nix/tests/power-loss/tools.nix { inherit pkgs; }}";
          # The managed provider's manifest for the server nix/tests/with-provisioned-clickhouse.py starts (the provisioned lane).
          PONYGIRLS_CLICKHOUSE_MANIFEST = "${(import ./nix/tests/provisioned-clickhouse-fixture.nix { inherit pkgs; }).manifest}";
          # Chronicle's POSIX bridge (nix/pkg/chronicle/posix-link.nix): the library its provider loads on the JVM, and the
          # archive and the packaged image's general options (nix/pkg/chronicle/image-options.nix) that chronicle/scripts/native.sh links with.
          CHRONICLE_POSIX_LIBRARY = (pkgs.callPackage ./nix/pkg/chronicle/posix-link.nix { }).library;
          CHRONICLE_POSIX_STATIC = (pkgs.callPackage ./nix/pkg/chronicle/posix-link.nix { }).staticLibraries;
          CHRONICLE_NATIVE_IMAGE_FLAGS = pkgs.lib.concatStringsSep " " (pkgs.callPackage ./nix/pkg/chronicle/image-options.nix { }).options;
        });
        packages = {
          llm-skills = skills.package;
          llm-contexts = contexts.package;
          llm-context-with-env = pkgs.runCommandLocal "context-with-env.md" { } ''
            : "${skills.package}"
            cp ${pkgs.writeText "context-with-env-body" (contexts.general + "\n\n" + skills.environmentContent)} "$out"
          '';
          agy = pkgs.callPackage ./nix/pkg/agy/package.nix { };
          claude-code = pkgs.callPackage ./nix/pkg/claude-code/package.nix { };
          codex = pkgs.callPackage ./nix/pkg/codex/package.nix { };
          pi-coding-agent = pkgs.callPackage ./nix/pkg/pi-coding-agent/package.nix { };
          pi-claude-code = pkgs.callPackage ./nix/pkg/pi-claude-code/package.nix {
            pi-coding-agent = self.packages.${system}.pi-coding-agent;
          };
          pi-claude-code-subagents = pkgs.callPackage ./nix/pkg/pi-claude-code-subagents/package.nix {
            inherit (self.packages.${system}) pi-coding-agent pi-claude-code ponygirls-pi-extensions;
          };
          ponygirls-pi-ui = pkgs.callPackage ./nix/pkg/pi-extensions/ponygirls-pi-ui/package.nix { inherit (self.packages.${system}) pi-coding-agent ponygirls-pi-settings; };
          ponygirls-pi-settings = pkgs.callPackage ./nix/pkg/pi-extensions/ponygirls-pi-settings/package.nix { pi-coding-agent = self.packages.${system}.pi-coding-agent; };
          ponygirls-pi-search = pkgs.callPackage ./nix/pkg/pi-extensions/ponygirls-pi-search/package.nix { inherit (self.packages.${system}) pi-coding-agent usearch-node; };
          usearch-node = pkgs.callPackage ./nix/pkg/usearch-node/package.nix { };
          reins-tsnet = pkgs.callPackage ./nix/pkg/reins/tsnet.nix { };
          ponygirls-pi-extensions = pkgs.callPackage ./nix/pkg/pi-extensions/package.nix {
            inherit (self.packages.${system}) pi-coding-agent ponygirls-pi-ui ponygirls-pi-settings ponygirls-pi-search;
          };
          pi-search-hub = pkgs.callPackage ./nix/pkg/pi-search-hub/package.nix {
            inherit (self.packages.${system}) pi-coding-agent ponygirls-pi-ui ponygirls-pi-settings;
          };
          codegraph = pkgs.callPackage ./nix/pkg/codegraph/package.nix { src = inputs.codegraph; };
          crawl4ai-mcp = pkgs.callPackage ./nix/pkg/crawl4ai/mcp.nix { };
          tokemon = pkgs.callPackage ./nix/pkg/tokemon/package.nix { };
          wait-until = pkgs.callPackage ./nix/pkg/wait-until/package.nix { };
          tui-tmux = pkgs.callPackage ./nix/pkg/tui-tmux/default.nix { };
          haystack = self.lib.mkHaystackPackage { inherit pkgs; };
          haystack-cli = self.lib.mkHaystackClientPackage { inherit pkgs; };
          chronicle-cli = self.lib.mkChronicleClientPackage { inherit pkgs; };
          service-test-fixture-tools = pkgs.callPackage ./nix/pkg/services/test-fixture-tools.nix { };
          haystack-proxy-fixture = import ./nix/tests/haystack-proxy-fixture.nix { inherit pkgs nixpkgs; haystackModule = self.nixosModules.haystack; haystackPackage = self.packages.${system}.haystack; };
          service-postgres-tools = pkgs.callPackage ./nix/pkg/services/postgres-tools.nix { };
          manure-clients = self.lib.mkManureClientPackage { inherit pkgs; };
          manure = self.lib.mkManurePackage { inherit pkgs; };
          chronicle-collector = pkgs.callPackage ./nix/pkg/chronicle/collector.nix { };
          chronicle-web = pkgs.callPackage ./nix/pkg/chronicle/web.nix { };
          rites-web = pkgs.callPackage ./nix/pkg/rites/web.nix { };
          ontology-web = pkgs.callPackage ./nix/pkg/ontology/web.nix { };
        } // pkgs.lib.optionalAttrs pkgs.stdenv.hostPlatform.isLinux {
          chronicle = self.lib.mkChroniclePackage { inherit pkgs; };
          blabber = self.lib.mkBlabberPackage { inherit pkgs; };
          reins = self.lib.mkReinsPackage { inherit pkgs; };
          reins-web = self.packages.${system}.reins.web;
          rites = self.lib.mkRitesPackage { inherit pkgs; };
          ontology = self.lib.mkOntologyPackage { inherit pkgs; };
          ontology-worker = self.packages.${system}.ontology.worker;
          rites-worker = self.packages.${system}.rites.worker;
          manure-posix-shared = (pkgs.callPackage ./nix/pkg/manure/posix.nix { }).shared;
          manure-posix-static = (pkgs.callPackage ./nix/pkg/manure/posix.nix { }).static;
          chronicle-native-dev = self.packages.${system}.chronicle.nativeArtifact;
          ponygirls-dev = pkgs.callPackage ./nix/pkg/developer.nix { squishLib = inputs.squish.lib; };
          chronicle-update-sbt-lock = pkgs.callPackage ./nix/pkg/chronicle/update-lock.nix { lockfileGenerator = inputs.squish.packages.${system}.generate-lockfile; };
          reins-update-sbt-lock = pkgs.callPackage ./nix/pkg/reins/update-lock.nix { lockfileGenerator = inputs.squish.packages.${system}.generate-lockfile; };
          crawl4ai = pkgs.callPackage ./nix/pkg/crawl4ai/package.nix { src = inputs.crawl4ai; };
          # Daemonless OCI images. The chronicle image wraps the default
          # package and therefore inherits its native build; a first
          # deployment wraps exact built store paths through lib.oci instead
          # (see nix/pkg/oci/default.nix).
          oci-haystack = (self.lib.oci { inherit pkgs; }).haystack { package = self.packages.${system}.haystack; };
          oci-manure = (self.lib.oci { inherit pkgs; }).manure { package = self.packages.${system}.manure; };
          oci-chronicle = (self.lib.oci { inherit pkgs; }).chronicle { package = self.packages.${system}.chronicle; };
          oci-crawl4ai = (self.lib.oci { inherit pkgs; }).crawl4ai {
            package = self.packages.${system}.crawl4ai;
            browsers = self.packages.${system}.crawl4ai.passthru.browsers;
          };
          oci-postgres = (self.lib.oci { inherit pkgs; }).postgres { };
          oci-redis = (self.lib.oci { inherit pkgs; }).redis { };
          reattach-llm = pkgs.callPackage ./nix/pkg/reattach-llm/default.nix { };
          yolo = pkgs.callPackage ./nix/pkg/yolo/default.nix { };
        } // pkgs.lib.optionalAttrs pkgs.stdenv.hostPlatform.isDarwin {
          yolo-darwin = pkgs.callPackage ./nix/pkg/yolo-darwin/default.nix {
            claude-code-sandbox = inputs.claude-code-sandbox.packages.${system}.default;
          };
          yolo = self.packages.${system}.yolo-darwin;
        };
        checks = {
          llm-skills = self.packages.${system}.llm-skills;
          llm-skills-validation = import ./nix/tests/llm-skills-validation.nix { inherit pkgs; };
          agentic-services-credentials = import ./nix/tests/agentic-services-credentials.nix { inherit pkgs; };
          crawl4ai-hm-eval = import ./nix/tests/crawl4ai-hm-eval.nix { inherit pkgs nixpkgs; };
          agy-hm-eval = import ./nix/tests/agy-hm-eval.nix { inherit pkgs; };
          codex-mcp-guard-hm-eval = import ./nix/tests/codex-mcp-guard-hm-eval.nix { inherit pkgs nixpkgs inputs; };
          chronicle-web = self.packages.${system}.chronicle-web;
          chronicle-collector = self.packages.${system}.chronicle-collector;
          pi-providers-hm-eval = pkgs.callPackage ./nix/tests/pi-providers-hm-eval.nix { };
          pi-search-hm-eval = pkgs.callPackage ./nix/tests/pi-search-hm-eval.nix { };
          pi-login-model-workaround = self.packages.${system}.pi-coding-agent.override { loginModelWorkaround = true; };
          general-context-hm-eval = import ./nix/tests/general-context-hm-eval.nix { inherit pkgs nixpkgs inputs; };
          agent-memory-hm-eval = import ./nix/tests/agent-memory-hm-eval.nix { inherit pkgs nixpkgs inputs; };
          notify-module = pkgs.callPackage ./nix/tests/notify-module.nix { };
          atlassian-hm-eval = import ./nix/tests/atlassian-hm-eval.nix { inherit pkgs nixpkgs inputs; };
          tui-terminal = self.packages.${system}.tui-tmux.tests.terminal;
          tui-hm-eval = import ./nix/hm/tui-tools-test.nix { inherit pkgs inputs; };
          haystack = self.packages.${system}.haystack;
          manure = self.packages.${system}.manure;
          manure-nixos-eval = import ./nix/tests/manure-nixos-eval.nix {
            inherit pkgs nixpkgs;
            manureModule = self.nixosModules.manure;
          };
          manure-hm-eval = import ./nix/tests/manure-hm-eval.nix {
            inherit pkgs nixpkgs inputs;
            manureModule = self.homeManagerModules.manure;
            yoloHmModule = import ./nix/hm/yolo.nix { inherit inputs; };
            podmanHmModule = import ./nix/hm/podman.nix;
          };
          service-cli-hm = import ./nix/tests/service-cli-hm.nix {
            inherit pkgs;
            chronicleModule = self.homeManagerModules.chronicle;
            haystackModule = self.homeManagerModules.haystack;
          };
          manure-client = import ./nix/tests/manure-client.nix {
            inherit pkgs;
            manurePackage = self.packages.${system}.manure;
          };
          manure-config = import ./nix/tests/manure-config.nix { inherit pkgs; manurePackage = self.packages.${system}.manure; };
          manure-backend = import ./nix/tests/manure-backend.nix { inherit pkgs; squishLib = inputs.squish.lib; };
          haystack-nixos-eval = import ./nix/tests/haystack-nixos-eval.nix { inherit pkgs nixpkgs; haystackModule = self.nixosModules.haystack; };
          haystack-hm-eval = import ./nix/tests/haystack-hm-eval.nix { inherit pkgs nixpkgs; haystackModule = self.homeManagerModules.haystack; };
          runtime-token = pkgs.runCommandLocal "runtime-token-test"
            { nativeBuildInputs = [ pkgs.bash pkgs.coreutils pkgs.gnugrep ]; }
            ''
              bash ${./nix/lib/runtime-token-test.sh} ${./nix/lib/runtime-token.sh}
              touch $out
            '';
          haystack-run-check = import ./nix/tests/haystack-run-check.nix { inherit pkgs nixpkgs; haystackModule = self.homeManagerModules.haystack; };
          pi-codegraph-wiring = import ./nix/lib/pi-codegraph-test.nix { inherit pkgs; };
          ponygirls-task-digest = pkgs.runCommand "ponygirls-task-digest-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            sdk = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
          } ''
            cp -r ${./nix/pkg/pi-extensions/task-digest} task-digest
            mkdir node_modules
            ln -s "$sdk/node_modules/@types" node_modules/@types
            cd task-digest
            tsc -p tsconfig.json
            node --test tests/*.test.ts
            touch $out
          '';
          ponygirls-ast-grep = pkgs.runCommand "ponygirls-ast-grep-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.git ];
            PI_AST_GREP_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_AST_GREP_EXTENSION = "${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-ast-grep/index.ts";
            PONYGIRLS_AST_GREP_BIN = pkgs.lib.getExe pkgs.ast-grep;
            PONYGIRLS_AST_GREP_GIT_BIN = pkgs.lib.getExe pkgs.git;
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME="$TMPDIR"
            cp -r ${./nix/pkg/pi-extensions/ponygirls-ast-grep} ponygirls-ast-grep
            chmod u+w ponygirls-ast-grep
            # The tests send a subagent's calls through the subagents
            # extension's own dispatcher, so both trees share node_modules.
            mkdir ponygirls-subagents
            cp -r ${./nix/pkg/pi-extensions/ponygirls-subagents/src} ponygirls-subagents/src
            mkdir -p node_modules/@earendil-works
            ln -s "$PI_AST_GREP_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_AST_GREP_SDK_ROOT/node_modules/@earendil-works/pi-agent-core" node_modules/@earendil-works/pi-agent-core
            ln -s "$PI_AST_GREP_SDK_ROOT/node_modules/typebox" node_modules/typebox
            ln -s "$PI_AST_GREP_SDK_ROOT/node_modules/@types" node_modules/@types
            cd ponygirls-ast-grep
            tsc -p tsconfig.json
            node --test *.test.ts *.test.mjs
            touch $out
          '';
          codegraph-bootstrap = pkgs.runCommand "codegraph-bootstrap-test" {
            nativeBuildInputs = [ pkgs.bash ];
            CODEGRAPH_TELEMETRY = "0";
          } ''
            export HOME="$TMPDIR"
            cp ${./nix/pkg/yolo/codegraph-bootstrap.sh} codegraph-bootstrap.sh
            cp ${./nix/pkg/yolo/codegraph-bootstrap-test.sh} codegraph-bootstrap-test.sh
            bash ./codegraph-bootstrap-test.sh ${self.packages.${system}.codegraph}/bin/codegraph ${pkgs.jq}/bin/jq ${pkgs.git}/bin/git
            touch $out
          '';
          ponygirls-codegraph = pkgs.runCommand "ponygirls-codegraph-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.git pkgs.flock ];
            PI_CODEGRAPH_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PONYGIRLS_CODEGRAPH_BIN = "${self.packages.${system}.codegraph}/bin/codegraph";
            PONYGIRLS_CODEGRAPH_FLOCK_BIN = "${pkgs.flock}/bin/flock";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME="$TMPDIR"
            cp -r ${./nix/pkg/pi-extensions/ponygirls-codegraph} ponygirls-codegraph
            chmod -R u+w ponygirls-codegraph
            cd ponygirls-codegraph
            mkdir -p node_modules/@earendil-works node_modules/@ponygirls
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s "$PI_CODEGRAPH_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_CODEGRAPH_SDK_ROOT/node_modules/@earendil-works/pi-tui" node_modules/@earendil-works/pi-tui
            ln -s "$PI_CODEGRAPH_SDK_ROOT/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test *.test.ts
            touch $out
          '';
          subagents-policy-shape = import ./nix/tests/subagents-policy-shape.nix { inherit pkgs nixpkgs inputs; };
          tokemon = self.packages.${system}.tokemon;
          wait-until = self.packages.${system}.wait-until;
          ponygirls-yolo-badge = pkgs.runCommand "ponygirls-yolo-badge-test" {
            nativeBuildInputs = [ pkgs.nodejs ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
          } ''
            node --test ${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-yolo-badge.test.mjs
            touch $out
          '';
          ponygirls-quirk-kimi-401-retry = pkgs.runCommand "ponygirls-quirk-kimi-401-retry-test" {
            nativeBuildInputs = [ pkgs.bun ];
          } ''
            cp -r ${./nix/pkg/pi-extensions} pi-extensions
            cd pi-extensions
            bun test ponygirls-quirk-kimi-401-retry.test.ts
            touch $out
          '';
          ponygirls-openai-fast = pkgs.runCommand "ponygirls-openai-fast-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_PACKAGE_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            cp -r ${./nix/pkg/pi-extensions} pi-extensions
            chmod -R u+w pi-extensions
            cd pi-extensions
            mkdir -p node_modules/@ponygirls node_modules/@earendil-works
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s "$PI_PACKAGE_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_PACKAGE_ROOT/node_modules/@types" node_modules/@types
            tsc --noEmit --strict --skipLibCheck --allowImportingTsExtensions --target ES2022 --module ESNext --moduleResolution bundler ponygirls-openai-fast.ts
            node --test ponygirls-openai-fast.test.mjs
            touch $out
          '';
          ponygirls-codex-limits = pkgs.runCommand "ponygirls-codex-limits-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_PACKAGE_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            cp -r ${./nix/pkg/pi-extensions/ponygirls-codex-limits} codex-limits
            cp ${./nix/pkg/pi-extensions/model-window.ts} model-window.ts
            mkdir -p ponygirls-subagents/src
            cp ${./nix/pkg/pi-extensions/ponygirls-subagents/src/parent-models.ts} ponygirls-subagents/src/parent-models.ts
            cp ${./nix/pkg/pi-extensions/ponygirls-subagents/src/errors.ts} ponygirls-subagents/src/errors.ts
            chmod -R u+w codex-limits
            cd codex-limits
            mkdir -p node_modules/@earendil-works
            ln -s "$PI_PACKAGE_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_PACKAGE_ROOT/node_modules/@earendil-works/pi-ai" node_modules/@earendil-works/pi-ai
            ln -s "$PI_PACKAGE_ROOT/node_modules/@types" node_modules/@types
            tsc --strict --noEmit --skipLibCheck --target esnext --module esnext --moduleResolution bundler --allowImportingTsExtensions index.ts
            node --test tests.mjs subagents.test.mjs metadata.test.mjs
            test -f ${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-codex-limits/index.ts
            touch $out
          '';
          ponygirls-codex-risk-retry = pkgs.runCommand "ponygirls-codex-risk-retry-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_RETRY_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_RETRY_GOALS_EXTENSION = "${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-codex-goals";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            cp ${./nix/pkg/pi-extensions/ponygirls-codex-risk-retry.ts} ponygirls-codex-risk-retry.ts
            cp ${./nix/pkg/pi-extensions/ponygirls-codex-risk-retry.test.mjs} ponygirls-codex-risk-retry.test.mjs
            mkdir -p node_modules/@earendil-works
            ln -s "$PI_RETRY_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_RETRY_SDK_ROOT/node_modules/@types" node_modules/@types
            tsc --strict --noEmit --skipLibCheck --target esnext --module esnext --moduleResolution bundler --allowImportingTsExtensions ponygirls-codex-risk-retry.ts
            node --test ponygirls-codex-risk-retry.test.mjs
            touch $out
          '';
          ponygirls-model-stats = pkgs.runCommand "ponygirls-model-stats-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
          } ''
            cp -r ${./nix/pkg/pi-extensions} pi-extensions
            chmod -R u+w pi-extensions
            cd pi-extensions
            mkdir -p node_modules/@ponygirls node_modules/@earendil-works
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/pi-tui" node_modules/@earendil-works/pi-tui
            ln -s "$PI_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core; do
              ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$PI_SDK_ROOT/node_modules/@types" node_modules/@types
            # No test loads the file that registers the command and the /pony entry.
            tsc --noEmit --strict --skipLibCheck --allowImportingTsExtensions --target ES2022 --module ESNext --moduleResolution bundler ponygirls-model-stats.ts
            node --test ponygirls-model-stats-state.test.ts ponygirls-model-stats-collector.test.ts table-viewport.test.ts
            touch $out
          '';
          rites-web = self.packages.${system}.rites-web;
          pi-search-hub = self.packages.${system}.pi-search-hub;
          pi-claude-code = pkgs.callPackage ./nix/pkg/pi-claude-code/check.nix {
            inherit (self.packages.${system}) pi-coding-agent pi-claude-code;
          };
          pi-claude-code-subagents = pkgs.callPackage ./nix/pkg/pi-claude-code-subagents/check.nix {
            inherit (self.packages.${system}) pi-coding-agent pi-claude-code pi-claude-code-subagents ponygirls-pi-extensions;
          };
          pi-search-hub-eval = pkgs.callPackage ./nix/pkg/pi-search-hub/eval/check.nix {
            inherit (self.packages.${system}) pi-coding-agent pi-search-hub;
          };
          ponygirls-pi-ui = pkgs.runCommand "ponygirls-pi-ui-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
          } ''
            cp -r ${./nix/pkg/pi-extensions/ponygirls-pi-ui} ponygirls-pi-ui
            chmod -R u+w ponygirls-pi-ui
            cd ponygirls-pi-ui
            mkdir -p node_modules/@earendil-works node_modules/@ponygirls
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/pi-tui" node_modules/@earendil-works/pi-tui
            ln -s "$PI_SDK_ROOT/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.ts
            : ${self.packages.${system}.ponygirls-pi-extensions}
            touch $out
          '';
          ponygirls-pi-settings = pkgs.runCommand "ponygirls-pi-settings-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            cp -r ${./nix/pkg/pi-extensions/ponygirls-pi-settings} ponygirls-pi-settings
            chmod -R u+w ponygirls-pi-settings
            cd ponygirls-pi-settings
            mkdir -p node_modules/@earendil-works ../node_modules/@ponygirls
            ln -s "$PI_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_SDK_ROOT/node_modules/@types" node_modules/@types
            ln -s ${self.packages.${system}.ponygirls-pi-settings} ../node_modules/@ponygirls/pi-settings
            tsc -p tsconfig.json
            node --test tests/*.test.ts
            cd ..
            node --input-type=module -e 'import { parseToggleCommand } from "@ponygirls/pi-settings"; if (parseToggleCommand("on").enabled !== true) throw new Error("Compiled settings import failed")'
            test ! -e ${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-pi-settings
            test "$(readlink ${self.packages.${system}.ponygirls-pi-extensions}/node_modules/@ponygirls/pi-settings)" = ${self.packages.${system}.ponygirls-pi-settings}
            touch $out
          '';
          usearch-node = pkgs.runCommand "usearch-node-test" {
            nativeBuildInputs = [ pkgs.nodejs ];
          } ''
            mkdir -p node_modules scratch
            ln -s ${self.packages.${system}.usearch-node} node_modules/usearch
            cp ${./nix/pkg/usearch-node/check.mjs} check.mjs
            node check.mjs "$PWD/scratch"
            touch $out
          '';
          ponygirls-pi-search = pkgs.runCommand "ponygirls-pi-search-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.python3 ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            EMBEDDING_MANIFEST_CASES = "${./shared/retrieval-core/src/test/resources/embedding-manifest-cases.json}";
            # The settings files that the evaluation of programs.pi.search.embedding produced, for the engine's reader.
            PI_SEARCH_SETTINGS_FILES = "${self.checks.${system}.pi-search-hm-eval}";
            # The package as it was before a document could name a group, built from its sources at 3ff457ff8 as the tests keep them.
            PI_SEARCH_LANDED = "${pkgs.callPackage ./nix/pkg/pi-extensions/ponygirls-pi-search/tests/landed-3ff457ff8/package.nix { inherit (self.packages.${system}) pi-coding-agent usearch-node; }}";
          } ''
            export HOME=$TMPDIR
            cp -r ${./nix/pkg/pi-extensions/ponygirls-pi-search} ponygirls-pi-search
            chmod -R u+w ponygirls-pi-search
            cd ponygirls-pi-search
            mkdir -p node_modules ../node_modules/@ponygirls
            ln -s "$PI_SDK_ROOT/node_modules/@types" node_modules/@types
            ln -s ${self.packages.${system}.usearch-node} node_modules/usearch
            ln -s ${self.packages.${system}.ponygirls-pi-search} ../node_modules/@ponygirls/pi-search
            tsc -p tsconfig.json
            mkdir -p "$out/node"
            status=0
            # NO_COLOR keeps ANSI sequences out of the JUnit XML. The gate rejects a failure, an error, a skip and a run
            # without a test, which a bare node --test does not all do.
            NO_COLOR=1 node --test --test-reporter=spec --test-reporter-destination=stdout \
              --test-reporter=junit --test-reporter-destination="$out/node/ponygirls-pi-search.xml" \
              tests/*.test.ts || status=$?
            python3 ${./scripts/junit-gate.py} --counts "$out/counts.json" "$out/node"
            test "$status" -eq 0
            cd ..
            node --input-type=module -e 'import { openSearchIndex } from "@ponygirls/pi-search"; const index = openSearchIndex({ directory: null }); index.put({ key: "k", digest: "d", text: "HTTPServer" }); if (index.words("server", { kind: "all" }, { limit: 1, offset: 0 }).total !== 1) throw new Error("Compiled search import failed")'
          '';
          ponygirls-session-index = pkgs.runCommand "ponygirls-session-index-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.python3 pkgs.git ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            cp ${./nix/pkg/pi-extensions/model-ids.ts} model-ids.ts
            cp -r ${./nix/pkg/pi-extensions/ponygirls-session-index} ponygirls-session-index
            # The project identity of the inbox, the Historian's redaction and the first line of recall's answers, at
            # the places they have in the bundle.
            mkdir -p ponygirls-inbox/src ponygirls-historian/src ponygirls-recall
            cp -r ${./nix/pkg/pi-extensions/ponygirls-recall/src} ponygirls-recall/src
            cp ${./nix/pkg/pi-extensions/ponygirls-inbox/src/project.ts} ponygirls-inbox/src/project.ts
            for source in evidence model validation chronicle-model; do
              cp ${./nix/pkg/pi-extensions/ponygirls-historian/src}/$source.ts ponygirls-historian/src/$source.ts
            done
            chmod -R u+w ponygirls-session-index
            mkdir -p node_modules/@ponygirls ponygirls-session-index/node_modules
            ln -s ${self.packages.${system}.ponygirls-pi-search} node_modules/@ponygirls/pi-search
            ln -s ${self.packages.${system}.ponygirls-pi-extensions}/node_modules/@ponygirls/chronicle-privacy node_modules/@ponygirls/chronicle-privacy
            # What the tool and the sessions of Pi in its tests need: the shared settings and the SDK.
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            mkdir -p node_modules/@earendil-works
            ln -s "$PI_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core pi-tui; do
              ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$PI_SDK_ROOT/node_modules/typebox" node_modules/typebox
            ln -s "$PI_SDK_ROOT/node_modules/@types" ponygirls-session-index/node_modules/@types
            cd ponygirls-session-index
            tsc -p tsconfig.json
            mkdir -p "$out/node"
            status=0
            # NO_COLOR keeps ANSI sequences out of the JUnit XML. The gate rejects a failure, an error, a skip and a run
            # without a test, which a bare node --test does not all do.
            NO_COLOR=1 node --test --test-reporter=spec --test-reporter-destination=stdout \
              --test-reporter=junit --test-reporter-destination="$out/node/ponygirls-session-index.xml" \
              tests/*.test.ts tests/*.test.mjs || status=$?
            python3 ${./scripts/junit-gate.py} --counts "$out/counts.json" "$out/node"
            test "$status" -eq 0
          '';
          ponygirls-parallel-writes = pkgs.runCommand "ponygirls-parallel-writes-test" {
            nativeBuildInputs = [ pkgs.nodejs ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_SEARCH_HUB = self.packages.${system}.pi-search-hub;
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            cp -r ${self.packages.${system}.ponygirls-pi-extensions} pi-extensions
            chmod -R u+w pi-extensions
            cd pi-extensions
            mkdir -p node_modules/@earendil-works
            ln -s "$PI_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core pi-tui; do
              ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$PI_SDK_ROOT/node_modules/typebox" node_modules/typebox
            node --experimental-transform-types --test parallel-writes.test.mjs
            touch $out
          '';
          ponygirls-model-picker = pkgs.runCommand "ponygirls-model-picker-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            cp -r ${./nix/pkg/pi-extensions} pi-extensions
            chmod -R u+w pi-extensions
            cd pi-extensions
            mkdir -p node_modules/@ponygirls node_modules/@earendil-works && ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/pi-tui" node_modules/@earendil-works/pi-tui
            ln -s "$PI_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core; do
              ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$PI_SDK_ROOT/node_modules/@types" node_modules/@types
            tsc --noEmit --strict --skipLibCheck --allowImportingTsExtensions --target ES2022 --module ESNext --moduleResolution bundler ponygirls-model-picker.ts
            node --experimental-transform-types --test ponygirls-model-picker-state.test.ts model-generations.test.ts ponygirls-model-picker.test.mjs
            touch $out
          '';
          ponygirls-usage = pkgs.runCommand "ponygirls-usage-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
          } ''
            cp -r ${./nix/pkg/pi-extensions} pi-extensions
            chmod -R u+w pi-extensions
            cd pi-extensions
            mkdir -p node_modules/@ponygirls node_modules/@earendil-works && ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/pi-tui" node_modules/@earendil-works/pi-tui
            ln -s "$PI_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core; do
              ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$PI_SDK_ROOT/node_modules/@types" node_modules/@types
            # Type-check the entry point; the session discovery test loads it through Pi.
            tsc --noEmit --strict --skipLibCheck --allowImportingTsExtensions --target ES2022 --module ESNext --moduleResolution bundler ponygirls-usage.ts
            node --test ponygirls-usage-state.test.ts
            touch $out
          '';
          ponygirls-model-ids = pkgs.runCommand "ponygirls-model-ids-test" { nativeBuildInputs = [ pkgs.nodejs ]; } ''
            cp ${./nix/pkg/pi-extensions/model-ids.ts} model-ids.ts
            cp ${./nix/pkg/pi-extensions/model-ids.test.ts} model-ids.test.ts
            node --test model-ids.test.ts
            touch $out
          '';
          ponygirls-codex-goals = pkgs.runCommand "ponygirls-codex-goals-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_GOALS_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            cp ${./nix/pkg/pi-extensions/model-ids.ts} model-ids.ts
            cp -r ${./nix/pkg/pi-extensions/ponygirls-codex-goals} ponygirls-codex-goals
            chmod -R u+w ponygirls-codex-goals
            cd ponygirls-codex-goals
            mkdir -p node_modules/@earendil-works
            mkdir -p node_modules/@ponygirls && ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s "$PI_GOALS_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_GOALS_SDK_ROOT/node_modules/@earendil-works/pi-tui" node_modules/@earendil-works/pi-tui
            ln -s "$PI_GOALS_SDK_ROOT/node_modules/typebox" node_modules/typebox
            ln -s "$PI_GOALS_SDK_ROOT/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.ts
            node --test tests/host.test.mjs
            touch $out
          '';
          ponygirls-context-archive = pkgs.runCommand "ponygirls-context-archive-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            sdk=${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo
            cp -r ${./nix/pkg/pi-extensions/ponygirls-context-archive} context-archive
            chmod -R u+w context-archive
            cd context-archive
            mkdir -p node_modules/@ponygirls
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s ${self.packages.${system}.ponygirls-pi-search} node_modules/@ponygirls/pi-search
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            mkdir -p node_modules/@earendil-works
            ln -s "$sdk" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core pi-tui; do
              ln -s "$sdk/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$sdk/node_modules/typebox" node_modules/typebox
            ln -s "$sdk/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.mjs
            touch $out
          '';
          ponygirls-compaction = pkgs.runCommand "ponygirls-compaction-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            sdk=${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo
            cp -r ${./nix/pkg/pi-extensions/ponygirls-compaction} compaction
            # The defaults file's format and threshold rule, shared with ponygirls-subagents.
            cp ${./nix/pkg/pi-extensions/compaction-defaults.ts} compaction-defaults.ts
            chmod -R u+w compaction
            cd compaction
            mkdir -p node_modules/@ponygirls
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            mkdir -p node_modules/@earendil-works
            ln -s "$sdk" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core pi-tui; do
              ln -s "$sdk/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$sdk/node_modules/typebox" node_modules/typebox
            ln -s "$sdk/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.mjs
            touch $out
          '';
          ponygirls-prompt-cache = pkgs.runCommand "ponygirls-prompt-cache-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            sdk=${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo
            cp -r ${./nix/pkg/pi-extensions/ponygirls-prompt-cache} prompt-cache
            cp ${./nix/pkg/pi-extensions/prompt-cache-preference.ts} prompt-cache-preference.ts
            chmod -R u+w prompt-cache
            mkdir -p node_modules/@ponygirls node_modules/@earendil-works
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s "$sdk" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core pi-tui; do
              ln -s "$sdk/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$sdk/node_modules/@types" node_modules/@types
            cd prompt-cache
            tsc -p tsconfig.json
            node --test tests/*.test.ts
            touch $out
          '';
          ponygirls-cuckoo = pkgs.runCommand "ponygirls-cuckoo-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_CUCKOO_EXTENSION = "${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-cuckoo/index.ts";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            sdk=${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo
            cp ${./nix/pkg/pi-extensions/model-ids.ts} model-ids.ts
            cp -r ${./nix/pkg/pi-extensions/ponygirls-cuckoo} cuckoo
            chmod -R u+w cuckoo
            cd cuckoo
            mkdir -p node_modules/@ponygirls node_modules/@earendil-works
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s "$sdk" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core pi-tui; do
              ln -s "$sdk/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$sdk/node_modules/typebox" node_modules/typebox
            ln -s "$sdk/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.mjs
            touch $out
          '';
          ponygirls-historian = pkgs.runCommand "ponygirls-historian-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.git ];
            PI_HISTORIAN_SUBAGENTS_EXTENSION = "${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-subagents/index.ts";
            PI_SUBAGENTS_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            sdk=${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo
            cp ${./nix/pkg/pi-extensions/model-ids.ts} model-ids.ts
            cp -r ${./nix/pkg/pi-extensions/ponygirls-historian} ponygirls-historian
            mkdir -p ponygirls-inbox/src
            cp ${./nix/pkg/pi-extensions/ponygirls-inbox/src/project.ts} ponygirls-inbox/src/project.ts
            chmod -R u+w ponygirls-historian
            cd ponygirls-historian
            mkdir -p node_modules/@ponygirls node_modules/@earendil-works
            ln -s ${self.packages.${system}.ponygirls-pi-extensions}/node_modules/@ponygirls/chronicle-api node_modules/@ponygirls/chronicle-api
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s ${self.packages.${system}.ponygirls-pi-search} node_modules/@ponygirls/pi-search
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s "$sdk" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core pi-tui; do
              ln -s "$sdk/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$sdk/node_modules/typebox" node_modules/typebox
            ln -s "$sdk/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.mjs
            PI_HISTORIAN_EXTENSION=${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-historian/index.ts node --test tests/host.test.mjs
            touch $out
          '';
          # The recall tool: type check, then its Node suites. They run the real historian_recall and context_recall,
          # so the two extensions stand beside it as in the bundle, under one node_modules; the sessions of Pi load
          # the three from the packaged tree.
          ponygirls-recall = pkgs.runCommand "ponygirls-recall-test" {
            # git: the Historian takes the session's project from the repository's common directory.
            # python3: Manure's own parser of its query expressions reads what the adapter of that source writes.
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.git pkgs.python3 ];
            PI_RECALL_EXTENSIONS = "${self.packages.${system}.ponygirls-pi-extensions}";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            # The suites keep their fixtures under the runtime directory, which the sandbox does not have.
            export XDG_RUNTIME_DIR=$TMPDIR/runtime
            mkdir -m 700 "$XDG_RUNTIME_DIR"
            sdk=${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo
            # The Blabber extension's tests reach the in-memory service of the shared client contract by its path in the
            # repository, and recall's test of a session with both extensions uses that service: the extensions stand
            # where they do in the repository, the suite under blabber/contract-suite as in the check ponygirls-blabber.
            mkdir -p nix/pkg/pi-extensions blabber
            cp -r ${./blabber/contract-suite} blabber/contract-suite
            cp -r ${./blabber/api-shapes} blabber/api-shapes
            chmod -R u+w blabber/contract-suite blabber/api-shapes
            mkdir -p blabber/contract-suite/node_modules/@ponygirls
            ln -s ${self.packages.${system}.ponygirls-pi-extensions}/node_modules/@ponygirls/blabber-api blabber/contract-suite/node_modules/@ponygirls/blabber-api
            ln -s "$sdk/node_modules/@types" blabber/contract-suite/node_modules/@types
            cd nix/pkg/pi-extensions
            cp -r ${./nix/pkg/pi-extensions/ponygirls-blabber} ponygirls-blabber
            cp ${./nix/pkg/pi-extensions/model-ids.ts} model-ids.ts
            cp -r ${./nix/pkg/pi-extensions/ponygirls-recall} ponygirls-recall
            cp -r ${./nix/pkg/pi-extensions/ponygirls-historian} ponygirls-historian
            cp -r ${./nix/pkg/pi-extensions/ponygirls-context-archive} ponygirls-context-archive
            mkdir -p ponygirls-inbox/src
            cp ${./nix/pkg/pi-extensions/ponygirls-inbox/src/project.ts} ponygirls-inbox/src/project.ts
            # The bound of a question of the session index, which recall's test of that source holds against its own
            # bound; the extension itself is loaded from the packaged tree, as pi loads it.
            mkdir -p ponygirls-session-index/src
            cp ${./nix/pkg/pi-extensions/ponygirls-session-index/src/question.ts} ponygirls-session-index/src/question.ts
            mkdir manure-source
            cp -r ${./manure/manure} manure-source/manure
            export RECALL_MANURE_SOURCE=$PWD/manure-source
            mkdir -p node_modules/@ponygirls node_modules/@earendil-works
            ln -s ${self.packages.${system}.ponygirls-pi-extensions}/node_modules/@ponygirls/blabber-api node_modules/@ponygirls/blabber-api
            ln -s ${self.packages.${system}.ponygirls-pi-extensions}/node_modules/@ponygirls/chronicle-api node_modules/@ponygirls/chronicle-api
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s ${self.packages.${system}.ponygirls-pi-search} node_modules/@ponygirls/pi-search
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s "$sdk" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core pi-tui; do
              ln -s "$sdk/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$sdk/node_modules/typebox" node_modules/typebox
            ln -s "$sdk/node_modules/@types" node_modules/@types
            cd ponygirls-recall
            tsc -p tsconfig.json
            # A case that waits for ever fails at this bound instead of holding the build.
            node --test --test-timeout=60000 tests/*.test.mjs
            touch $out
          '';
          ponygirls-reins = pkgs.runCommand "ponygirls-reins-test" {
            nativeBuildInputs = [ pkgs.nodejs_24 pkgs.typescript pkgs.git ];
            sdk = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR PI_CODING_AGENT_DIR=$TMPDIR/agent
            cp -r ${self.packages.${system}.ponygirls-pi-extensions} pi-extensions
            chmod -R u+w pi-extensions
            cd pi-extensions
            mkdir -p node_modules/@earendil-works
            ln -s "$sdk" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core pi-tui; do
              ln -s "$sdk/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$sdk/node_modules/@types" node_modules/@types
            ln -s "$sdk/node_modules/typebox" node_modules/typebox
            cd ponygirls-reins
            tsc -p tsconfig.json
            node --test tests/*.test.ts tests/*.test.mjs
            touch $out
          '';
          ponygirls-inbox = pkgs.runCommand "ponygirls-inbox-test" {
            nativeBuildInputs = [ pkgs.nodejs_24 pkgs.typescript pkgs.git ];
            PG_BIN = "${pkgs.postgresql_18}/bin";
            PI_INBOX_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            cp ${./nix/pkg/pi-extensions/model-ids.ts} model-ids.ts
            cp -r ${./nix/pkg/pi-extensions/ponygirls-inbox} ponygirls-inbox
            chmod -R u+w ponygirls-inbox
            cd ponygirls-inbox
            mkdir -p node_modules/@earendil-works
            mkdir -p node_modules/@ponygirls && ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s "$PI_INBOX_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_INBOX_SDK_ROOT/node_modules/@earendil-works/pi-tui" node_modules/@earendil-works/pi-tui
            ln -s "$PI_INBOX_SDK_ROOT/node_modules/typebox" node_modules/typebox
            ln -s "$PI_INBOX_SDK_ROOT/node_modules/@types" node_modules/@types
            ln -s ${self.packages.${system}.ponygirls-pi-extensions}/node_modules/pg node_modules/pg
            tsc -p tsconfig.json
            node --test tests/*.test.ts tests/*.test.mjs
            touch $out
          '';
          # The Blabber extension: type check, then its Node suites (the in-memory service of the shared client
          # contract suite on a manual clock; the suite itself with the extension's HTTP client against that service
          # behind its loopback bridge). The suite is imported by its path in the repository, so both trees keep
          # their places: the extension under nix/pkg/pi-extensions, the suite under blabber/contract-suite, which
          # resolves the generated codecs and the Node type declarations as the check blabber-contract-suite does.
          ponygirls-blabber = pkgs.runCommand "ponygirls-blabber-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.python3 ];
            PI_BLABBER_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            mkdir -p nix/pkg/pi-extensions blabber
            cp -r ${./blabber/contract-suite} blabber/contract-suite
            cp -r ${./blabber/api-shapes} blabber/api-shapes
            chmod -R u+w blabber/contract-suite blabber/api-shapes
            mkdir -p blabber/contract-suite/node_modules/@ponygirls
            ln -s ${self.packages.${system}.ponygirls-pi-extensions}/node_modules/@ponygirls/blabber-api blabber/contract-suite/node_modules/@ponygirls/blabber-api
            ln -s "$PI_BLABBER_SDK_ROOT/node_modules/@types" blabber/contract-suite/node_modules/@types
            cp -r ${./nix/pkg/pi-extensions/ponygirls-blabber} nix/pkg/pi-extensions/ponygirls-blabber
            chmod -R u+w nix/pkg/pi-extensions/ponygirls-blabber
            cd nix/pkg/pi-extensions/ponygirls-blabber
            mkdir -p node_modules/@earendil-works node_modules/@ponygirls
            ln -s ${self.packages.${system}.ponygirls-pi-extensions}/node_modules/@ponygirls/blabber-api node_modules/@ponygirls/blabber-api
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s "$PI_BLABBER_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_BLABBER_SDK_ROOT/node_modules/@earendil-works/pi-tui" node_modules/@earendil-works/pi-tui
            ln -s "$PI_BLABBER_SDK_ROOT/node_modules/typebox" node_modules/typebox
            ln -s "$PI_BLABBER_SDK_ROOT/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            mkdir -p "$out/node"
            status=0
            # The sandbox's output is a terminal: without NO_COLOR a failure message carries ANSI sequences into the JUnit
            # XML, and the gate crashes instead of reporting.
            NO_COLOR=1 node --test --test-reporter=spec --test-reporter-destination=stdout \
              --test-reporter=junit --test-reporter-destination="$out/node/ponygirls-blabber.xml" \
              tests/*.test.ts tests/*.test.mjs || status=$?
            python3 ${./scripts/junit-gate.py} --counts "$out/counts.json" "$out/node"
            exit "$status"
          '';
          blabber-hm-eval = import ./nix/tests/blabber-hm-eval.nix { inherit pkgs nixpkgs inputs; };
          blabber-contract-suite = import ./nix/tests/blabber-contract-suite.nix { inherit pkgs; piExtensions = self.packages.${system}.ponygirls-pi-extensions; piSdk = self.packages.${system}.pi-coding-agent; };
          ponygirls-tokemon = pkgs.runCommand "ponygirls-tokemon-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.python3 ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            cp -r ${./nix/pkg/pi-extensions/ponygirls-tokemon} ponygirls-tokemon
            cp ${./nix/pkg/pi-extensions/model-generations.ts} model-generations.ts
            chmod -R u+w ponygirls-tokemon
            cd ponygirls-tokemon
            export TOKEMON_PYTHON_SOURCE=${./nix/pkg/tokemon/src}
            mkdir -p node_modules/@earendil-works
            mkdir -p node_modules/@ponygirls && ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s "$PI_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/pi-tui" node_modules/@earendil-works/pi-tui
            ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/pi-ai" node_modules/@earendil-works/pi-ai
            ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/pi-agent-core" node_modules/@earendil-works/pi-agent-core
            ln -s "$PI_SDK_ROOT/node_modules/typebox" node_modules/typebox
            ln -s "$PI_SDK_ROOT/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.ts
            touch $out
          '';
          ponygirls-tools-explorer = pkgs.runCommand "ponygirls-tools-explorer-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_TOOLS_EXPLORER_EXTENSION = "${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-tools-explorer";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            cp -r ${./nix/pkg/pi-extensions/ponygirls-tools-explorer} ponygirls-tools-explorer
            chmod -R u+w ponygirls-tools-explorer
            cd ponygirls-tools-explorer
            mkdir -p node_modules/@earendil-works node_modules/@ponygirls
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s "$PI_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core pi-tui; do
              ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$PI_SDK_ROOT/node_modules/typebox" node_modules/typebox
            ln -s "$PI_SDK_ROOT/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.ts
            touch $out
          '';
          ponygirls-verify-review = pkgs.runCommand "ponygirls-verify-review-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.git pkgs.bash ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_VERIFY_REVIEW_EXTENSIONS = self.packages.${system}.ponygirls-pi-extensions;
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            cp "$PI_VERIFY_REVIEW_EXTENSIONS/model-ids.ts" model-ids.ts
            cp -r "$PI_VERIFY_REVIEW_EXTENSIONS/ponygirls-verify-review" extension
            chmod -R u+w extension
            cd extension
            mkdir -p node_modules/@earendil-works
            ln -s "$PI_VERIFY_REVIEW_EXTENSIONS/node_modules/@ponygirls" node_modules/@ponygirls
            ln -s "$PI_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core pi-tui; do
              ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$PI_SDK_ROOT/node_modules/typebox" node_modules/typebox
            ln -s "$PI_SDK_ROOT/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.ts
            touch $out
          '';
          ponygirls-pony = pkgs.runCommand "ponygirls-pony-test" {
            # git: extensions loaded beside the overview resolve the session's project with it.
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.git ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            # The packaged tree: the overview is loaded from it beside the extensions it lists.
            PI_PONY_EXTENSIONS = "${self.packages.${system}.ponygirls-pi-extensions}";
            PI_PONY_SEARCH_HUB = "${self.packages.${system}.pi-search-hub}/extensions/search-hub.ts";
            # ponygirls-subagents binds no session without the SDK its workers load.
            PI_SUBAGENTS_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            cp -r ${./nix/pkg/pi-extensions/ponygirls-pony} ponygirls-pony
            chmod -R u+w ponygirls-pony
            cd ponygirls-pony
            mkdir -p node_modules/@earendil-works node_modules/@ponygirls
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s "$PI_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core pi-tui; do
              ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$PI_SDK_ROOT/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.ts
            touch $out
          '';
          ponygirls-chronicle = pkgs.runCommand "ponygirls-chronicle-test" {
            # git: the extension takes the session's project from the repository's common directory.
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.git ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            # The packaged overview: the extension's entry is read inside it.
            PI_CHRONICLE_PONY = "${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-pony";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            cp -r ${./nix/pkg/pi-extensions/ponygirls-chronicle} ponygirls-chronicle
            # The project identity, shared with ponygirls-inbox and ponygirls-historian.
            mkdir -p ponygirls-inbox/src
            cp ${./nix/pkg/pi-extensions/ponygirls-inbox/src/project.ts} ponygirls-inbox/src/project.ts
            chmod -R u+w ponygirls-chronicle
            cd ponygirls-chronicle
            mkdir -p node_modules/@earendil-works node_modules/@ponygirls
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s "$PI_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core pi-tui; do
              ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$PI_SDK_ROOT/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.ts
            touch $out
          '';
          ponygirls-bg-tasks =
            let
              pi = self.packages.${system}.pi-coding-agent;
              # The same executables the Home Manager wrapper supplies (wrapper-args.nix).
              runtime = pkgs.callPackage ./nix/pkg/pi-extensions/ponygirls-bg-tasks/wrapper-args.nix { };
              isDarwin = pkgs.stdenv.hostPlatform.isDarwin;
              piWrapped = pkgs.runCommand "pi-bg-tasks-wrapped" { nativeBuildInputs = [ pkgs.makeWrapper ]; } ''
                makeWrapper ${pi}/bin/pi $out/bin/pi ${runtime.args}
              '';
            in
            pkgs.runCommand "ponygirls-bg-tasks-test" (runtime.env // {
              nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.python3 pkgs.bash pkgs.coreutils pkgs.unixtools.ps ];
              __darwinAllowLocalNetworking = isDarwin;
              PI_BG_TASKS_SDK_ROOT = "${pi}/lib/node_modules/pi-monorepo";
              PI_BG_TASKS_PI = "${piWrapped}/bin/pi";
              PI_BG_TASKS_EXTENSION = "${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-bg-tasks";
              PI_OFFLINE = "1";
              PI_TELEMETRY = "0";
            }) ''
              export HOME=$TMPDIR
              cp ${./nix/pkg/pi-extensions/model-ids.ts} model-ids.ts
              cp -r ${./nix/pkg/pi-extensions/task-digest} task-digest
              cp -r ${./nix/pkg/pi-extensions/ponygirls-bg-tasks} ponygirls-bg-tasks
              chmod -R u+w ponygirls-bg-tasks
              cd ponygirls-bg-tasks
              mkdir -p node_modules/@earendil-works
              mkdir -p node_modules/@ponygirls && ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
              ln -s "$PI_BG_TASKS_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
              ln -s "$PI_BG_TASKS_SDK_ROOT/node_modules/@earendil-works/pi-tui" node_modules/@earendil-works/pi-tui
              ln -s "$PI_BG_TASKS_SDK_ROOT/node_modules/@earendil-works/pi-ai" node_modules/@earendil-works/pi-ai
              ln -s "$PI_BG_TASKS_SDK_ROOT/node_modules/@earendil-works/pi-agent-core" node_modules/@earendil-works/pi-agent-core
              ln -s "$PI_BG_TASKS_SDK_ROOT/node_modules/typebox" node_modules/typebox
              ln -s "$PI_BG_TASKS_SDK_ROOT/node_modules/@types" node_modules/@types
              tsc -p tsconfig.json
              python3 -m unittest discover -s tests -p '*_test.py'
              node --test tests/*.test.ts tests/*.test.mjs
              touch $out
            '';
          yolo-profile = pkgs.runCommand "yolo-profile-test" {
            nativeBuildInputs = [ pkgs.bash pkgs.jq pkgs.coreutils pkgs.gnugrep pkgs.gawk pkgs.python3 pkgs.sqlite pkgs.util-linux ];
          } ''
            cp -r ${./nix/pkg/yolo} yolo
            chmod -R u+w yolo
            cd yolo
            export YOLO_RUNTIME_TOKEN_HELPER=${import ./nix/lib/runtime-token.nix { inherit pkgs; }}
            bash llm-sandbox-test.sh
            bash mounts-test.sh linux
            python3 cowboy-ride-test.py -v
            bash profile-test.sh
            bash resource-limits-test.sh
            bash sandbox-entrypoint-test.sh
            touch $out
          '';
          yolo-tmux-broker = pkgs.runCommand "yolo-tmux-broker-test" {
            nativeBuildInputs = [ pkgs.python3 ];
            __darwinAllowLocalNetworking = pkgs.stdenv.hostPlatform.isDarwin;
          } ''
            install -Dm644 ${./nix/pkg/yolo/clipboard-proxy-tmux-test.py} yolo/clipboard-proxy-tmux-test.py
            install -Dm644 ${./nix/pkg/agent-notify/tmux-window-format.txt} agent-notify/tmux-window-format.txt
            python3 yolo/clipboard-proxy-tmux-test.py \
              ${self.packages.${system}.yolo.passthru.clipboardProxy}/bin/yolo-clipboard-proxy \
              ${pkgs.tmux}/bin/tmux
            touch $out
          '';
          yolo-managed-config-eval = import ./nix/tests/yolo-managed-config-eval.nix {
            inherit pkgs nixpkgs;
          };
          yolo-claude-dispatch = import ./nix/tests/yolo-claude-dispatch.nix {
            inherit pkgs nixpkgs;
          };
          yolo-darwin-profile = pkgs.runCommand "yolo-darwin-profile-test" {
            nativeBuildInputs = [ pkgs.bash pkgs.jq pkgs.coreutils pkgs.gnugrep pkgs.gawk pkgs.python3 pkgs.sqlite ];
          } ''
            cp -r ${./nix/pkg/yolo} yolo
            cp -r ${./nix/pkg/yolo-darwin} yolo-darwin
            chmod -R u+w yolo yolo-darwin
            export YOLO_RUNTIME_TOKEN_HELPER=${import ./nix/lib/runtime-token.nix { inherit pkgs; }}
            bash yolo-darwin/profile-test.sh
            bash yolo/mounts-test.sh darwin
            touch $out
          '';
          yolo-token-registrations-eval = import ./nix/tests/yolo-token-registrations-eval.nix {
            inherit pkgs nixpkgs;
          };
          yolo-profile-config-eval = import ./nix/tests/yolo-profile-config-eval.nix {
            inherit pkgs nixpkgs;
            yoloHmModule = import ./nix/hm/yolo.nix { inherit inputs; };
          };
          yolo-mounts-eval = import ./nix/tests/yolo-mounts-eval.nix {
            inherit pkgs nixpkgs;
            yoloHmModule = import ./nix/hm/yolo.nix { inherit inputs; };
          };
          yolo-forge-tokens-eval = import ./nix/tests/yolo-forge-tokens-eval.nix {
            inherit pkgs nixpkgs;
            yoloHmModule = import ./nix/hm/yolo.nix { inherit inputs; };
          };
        } // pkgs.lib.optionalAttrs pkgs.stdenv.hostPlatform.isLinux {
          chronicle = self.packages.${system}.chronicle;
          rites = self.packages.${system}.rites;
          rites-backend = pkgs.callPackage ./nix/pkg/rites/backend-tests.nix { squishLib = inputs.squish.lib; };
          rites-browser = pkgs.callPackage ./nix/pkg/rites/browser-tests.nix { };
          chronicle-backend = self.packages.${system}.chronicle.backendValidation;
          chronicle-protocol = self.packages.${system}.chronicle.protocolValidation;
          inherit (import ./nix/tests/jvm-suites.nix { inherit pkgs; squishLib = inputs.squish.lib; })
            chronicle-backend-full chronicle-clickhouse-jvm chronicle-mongodb-jvm haystack-jvm haystack-clickhouse-jvm haystack-mongodb-jvm haystack-clickhouse-provisioned-jvm haystack-both-stores-jvm blabber-jvm
            blabber-clickhouse-jvm blabber-mongodb-jvm manure-clickhouse-jvm manure-mongodb-jvm shared-jvm
            clickhouse-runtime-jvm mongodb-runtime-jvm
            service-auth-clickhouse-jvm service-auth-mongodb-jvm retrieval-clickhouse-jvm retrieval-mongodb-jvm;
          chronicle-browser = pkgs.callPackage ./nix/tests/chronicle-browser.nix { };
          # Chronicle's POSIX provider in a static image linked as Chronicle's is (nix/pkg/chronicle/posix-link.nix) and on the JVM.
          chronicle-posix-link = import ./nix/tests/chronicle-posix-link.nix { inherit pkgs; squishLib = inputs.squish.lib; };
          # The packaged executable natively under the private-root wrapper (Q674): directory serving on both stores, the transfers to MongoDB.
          chronicle-posix-native = import ./nix/tests/chronicle-posix-native.nix { inherit pkgs; squishLib = inputs.squish.lib; chroniclePackage = self.packages.${system}.chronicle; };
          chronicle-account-e2e = pkgs.callPackage ./nix/tests/chronicle-account-e2e.nix {
            chroniclePackage = self.packages.${system}.chronicle;
            fixtureTools = self.packages.${system}.service-test-fixture-tools;
          };
          chronicle-models-e2e = pkgs.callPackage ./nix/tests/chronicle-models-e2e.nix {
            chroniclePackage = self.packages.${system}.chronicle;
            fixtureTools = self.packages.${system}.service-test-fixture-tools;
          };
          chronicle-eval = pkgs.callPackage ./nix/tests/chronicle-eval.nix { };
          account-web-browser = pkgs.callPackage ./nix/tests/account-web-browser.nix { };
          models-web-browser = pkgs.callPackage ./nix/tests/models-web-browser.nix { };
          manure-native = import ./nix/tests/manure-native.nix { inherit pkgs; manurePackage = self.packages.${system}.manure; };
          haystack-proxy = import ./nix/tests/haystack-proxy.nix { inherit pkgs inputs; haystackPackage = self.packages.${system}.haystack; };
          hm-service-unit-graph-vm = import ./nix/tests/hm-service-unit-graph-vm.nix {
            inherit pkgs;
            chronicleHmModule=self.homeManagerModules.chronicleServer;
            agenticHmModule=self.homeManagerModules.agenticServicesServer;
          };
          service-unit-graph-vm = import ./nix/tests/service-unit-graph-vm.nix {
            inherit pkgs nixpkgs;
            chronicleModule=self.nixosModules.chronicle;
            haystackModule=self.nixosModules.haystack;
            manureModule=self.nixosModules.manure;
          };
          # The managed ClickHouse provider's own units under real systemd: the NixOS module's, and Home Manager's user units.
          clickhouse-unit-graph-vm = import ./nix/tests/clickhouse-unit-graph-vm.nix { inherit pkgs; clickhouseModule = self.nixosModules.service-clickhouse; };
          hm-clickhouse-unit-graph-vm = import ./nix/tests/hm-clickhouse-unit-graph-vm.nix { inherit pkgs; clickhouseHmModule = self.homeManagerModules.service-clickhouse; };
          # What follows an end of the provider's server process by its unit's policy (a start at once, the pause, the start limit).
          clickhouse-unit-restart-policy-vm = import ./nix/tests/clickhouse-unit-restart-policy-vm.nix { inherit pkgs; clickhouseModule = self.nixosModules.service-clickhouse; };
          # Haystack's NixOS module on that provider, with the native server: the units at boot, the API, the server's restarts.
          haystack-clickhouse-vm = import ./nix/tests/haystack-clickhouse-vm.nix {
            inherit pkgs;
            haystackModule = self.nixosModules.haystack;
            haystackPackage = self.packages.${system}.haystack;
          };
          # The cut-over of that module from PostgreSQL to ClickHouse as an operator makes it: the generation with both
          # sections, the migration's unit (refused beside the server, stopped, started again, ended), the generation
          # that selects ClickHouse; the server under a heap bound. And the way back: the generation on the retired
          # PostgreSQL store refused, the unit of revert-store, the generation on PostgreSQL serving again.
          haystack-migrate-store-vm = import ./nix/tests/haystack-migrate-store-vm.nix {
            inherit pkgs;
            haystackModule = self.nixosModules.haystack;
            haystackPackage = self.packages.${system}.haystack;
          };
          # The migration's unit of the Home Manager module and the two of the way back in a user manager: their
          # graph, with a stand-in for the server.
          hm-haystack-migrate-store-unit-graph-vm = import ./nix/tests/hm-haystack-migrate-store-unit-graph-vm.nix {
            inherit pkgs;
            agenticHmModule = self.homeManagerModules.agenticServicesServer;
          };
          haystack-browser = import ./nix/tests/haystack-browser.nix {
            inherit pkgs;
            haystackPackage = self.packages.${system}.haystack;
            proxyFixture = self.packages.${system}.haystack-proxy-fixture;
            fixtureTools = self.packages.${system}.service-test-fixture-tools;
          };
          haystack-native = import ./nix/tests/haystack-native.nix { inherit pkgs; haystackPackage = self.packages.${system}.haystack; };
          # The same transport suites against the same executable, its configuration selecting ClickHouse, on a ClickHouse
          # server the check owns.
          haystack-clickhouse-native = import ./nix/tests/haystack-native.nix {
            inherit pkgs;
            haystackPackage = self.packages.${system}.haystack;
            storage = "clickhouse";
          };
          # What both module families render for PostgreSQL and for ClickHouse, given to the native check-config.
          haystack-module-config = import ./nix/tests/haystack-module-config.nix {
            inherit pkgs nixpkgs;
            haystackPackage = self.packages.${system}.haystack;
            haystackModule = self.nixosModules.haystack;
          };
          # `haystack-server migrate-store` as the same executable runs it, on an owned PostgreSQL database and an owned
          # ClickHouse server in one sandbox.
          haystack-migrate-store-native = import ./nix/tests/haystack-migrate-store-native.nix { inherit pkgs; haystackPackage = self.packages.${system}.haystack; };
          reins-modules = import ./nix/tests/reins-modules.nix {
            inherit pkgs nixpkgs;
            clientModule = self.homeManagerModules.reins;
            devLlmModule = self.homeManagerModules.dev-llm;
            serverModule = self.homeManagerModules.reinsServer;
            nixosModule = self.nixosModules.reins;
          };
          reins-native = import ./nix/tests/reins-native.nix {
            inherit pkgs;
            reinsPackage = self.packages.${system}.reins;
            pi = self.packages.${system}.pi-coding-agent;
            extensions = self.packages.${system}.ponygirls-pi-extensions;
          };
          blabber = self.packages.${system}.blabber;
          blabber-native = import ./nix/tests/blabber-native.nix { inherit pkgs; blabberPackage = self.packages.${system}.blabber; };
          # The contract suite's real-server world against the packaged native executable on the owned fixture (U12).
          blabber-contract-native = import ./nix/tests/blabber-contract-native.nix {
            inherit pkgs;
            blabberPackage = self.packages.${system}.blabber;
            piExtensions = self.packages.${system}.ponygirls-pi-extensions;
          };
          # The dashboard in Chromium against the contract suite's in-memory service (U15); the package's build holds the
          # dashboard's type check and Node cases.
          blabber-browser = pkgs.callPackage ./nix/tests/blabber-browser.nix { blabberWeb = self.packages.${system}.blabber.web; };
          blabber-hm-server = import ./nix/tests/blabber-hm-server.nix { inherit pkgs; blabberPackage = self.packages.${system}.blabber; };
          # The listener the stack renders for Blabber, run by nginx in front of a recording stub backend.
          blabber-proxy = import ./nix/tests/blabber-proxy.nix { inherit pkgs; };
          readme-hm-server = import ./nix/tests/readme-hm-server.nix { inherit pkgs inputs; ponygirls = self; };
          shared-services-modules = import ./nix/tests/shared-services-modules.nix { inherit pkgs nixpkgs inputs; };
          service-accounts = import ./nix/tests/service-accounts.nix { inherit pkgs nixpkgs inputs; };
          shared-postgres-modules = import ./nix/tests/shared-postgres-modules.nix { inherit pkgs nixpkgs; };
          provider-credential-transports = import ./nix/tests/provider-credential-transports.nix { inherit pkgs; };
          shared-postgres = import ./nix/tests/shared-postgres.nix { inherit pkgs; };
          shared-clickhouse = import ./nix/tests/shared-clickhouse.nix { inherit pkgs; };
          shared-clickhouse-modules = import ./nix/tests/shared-clickhouse-modules.nix { inherit pkgs nixpkgs inputs; };
          chronicle-modules = import ./nix/tests/chronicle-modules.nix { inherit pkgs nixpkgs; chronicleModule = self.nixosModules.chronicle; };
          chronicle-hm-server = import ./nix/tests/chronicle-hm-server.nix { inherit pkgs; chronicleModule = self.homeManagerModules.chronicleServer; };
          embedding-server-hm-eval = import ./nix/tests/embedding-server-hm-eval.nix { inherit pkgs; embeddingServerModule = self.homeManagerModules.embeddingServer; };
          agentic-services-hm-eval = import ./nix/tests/agentic-services-hm-eval.nix { inherit pkgs inputs; agenticServicesModule = self.homeManagerModules.agenticServicesServer; };
          chronicle-models = import ./nix/tests/chronicle-models.nix { inherit pkgs nixpkgs; chronicleModule = self.nixosModules.chronicle; };
          manure-direct-jni = pkgs.callPackage ./nix/pkg/manure/direct-jni.nix { };
          manure-posix-acceptance = pkgs.callPackage ./nix/pkg/manure/posix-acceptance.nix { squishLib = inputs.squish.lib; };
          posix-jni-extensions = pkgs.callPackage ./nix/tests/posix-jni-extensions.nix { };
          backend-source = import ./nix/tests/backend-source.nix { inherit pkgs; };
          chronicle-sbt-lock = import ./nix/tests/chronicle-sbt-lock.nix { inherit pkgs; };
          chronicle-sbt-lock-helper = let
            updater = pkgs.callPackage ./nix/pkg/chronicle/update-lock.nix {
              lockfileGenerator = pkgs.writeShellScriptBin "squish-lockfile" "exit 99";
            };
          in pkgs.runCommand "chronicle-sbt-lock-helper-test" { nativeBuildInputs = [ pkgs.python3 ]; } ''
            python3 ${./nix/pkg/chronicle/check-lock-guards.py} ${updater}/bin/chronicle-update-sbt-lock
            touch "$out"
          '';
          # The full suite requires Linux /proc process identity and bubblewrap.
          ponygirls-subagents = checkContextExtension "ponygirls-subagents" "ponygirls-context-junkie";
          ponygirls-context-junkie = checkContextExtension "ponygirls-context-junkie" "ponygirls-subagents";
          podman-module = import ./nix/tests/podman-module.nix { inherit pkgs nixpkgs; podmanModule = self.nixosModules.podman; };
          crawl4ai-startup = import ./nix/tests/crawl4ai-startup.nix { inherit pkgs; package = self.packages.${system}.crawl4ai; };
          oci-images = import ./nix/tests/oci-images.nix { inherit pkgs; oci = self.lib.oci { inherit pkgs; }; };
          crawl4ai-module = import ./nix/tests/crawl4ai-module.nix {
            inherit pkgs nixpkgs;
            crawl4aiModule = self.nixosModules.crawl4ai;
            crawl4aiIsolationModule = self.nixosModules.crawl4ai-isolation;
            crawl4aiPackage = self.packages.${system}.crawl4ai;
          };
        } // chroniclePairParts;
        # Tier F aggregates (`nix build .#verify-<service>`, scripts/verify) link their member checks; Tier X checks are
        # built only on demand (`nix build .#onDemand.<name>`), never by `nix flake check`.
        legacyPackages = pkgs.lib.optionalAttrs pkgs.stdenv.hostPlatform.isLinux (
          let
            checks = self.checks.${system};
            packages = self.packages.${system};
            chronicle = {
              inherit (checks) chronicle chronicle-backend-full chronicle-browser chronicle-account-e2e chronicle-models-e2e chronicle-web chronicle-collector chronicle-protocol
                chronicle-eval chronicle-modules chronicle-models chronicle-hm-server shared-jvm chronicle-posix-link chronicle-posix-native
                # The shared Models view, which all four dashboards mount (shared/models-web).
                models-web-browser
                # Chronicle's ClickHouse storage, which no configuration selects yet, and the engine it is built on
                # (shared/clickhouse-runtime).
                chronicle-clickhouse-jvm clickhouse-runtime-jvm
                # Chronicle's MongoDB storage, which no configuration selects, and the runtime it is built on
                # (shared/mongodb-runtime).
                chronicle-mongodb-jvm mongodb-runtime-jvm;
              inherit (packages) chronicle-cli;
              # The shared retrieval index on the MongoDB runtime (shared/retrieval-mongodb), which no service is wired to.
              inherit (checks) retrieval-mongodb-jvm service-auth-mongodb-jvm;
              # Every part of both pair lanes, however many each runner makes: the set the checks export.
            } // chroniclePairParts;
            haystack = {
              inherit (checks) haystack haystack-jvm haystack-native haystack-browser haystack-proxy haystack-nixos-eval
                haystack-hm-eval haystack-run-check shared-jvm account-web-browser models-web-browser
                # The modules' renderings for both stores against the native check-config.
                haystack-module-config
                # Haystack's ClickHouse storage, and the engine and the two shared adapters it is built on
                # (shared/clickhouse-runtime, shared/service-auth-clickhouse, shared/retrieval-clickhouse).
                haystack-clickhouse-jvm clickhouse-runtime-jvm service-auth-clickhouse-jvm retrieval-clickhouse-jvm
                # The same storage as the restricted user of a database the managed ClickHouse provider made (nix/clickhouse).
                haystack-clickhouse-provisioned-jvm haystack-mongodb-jvm
                # The native executable serving its HTTP API on ClickHouse: haystack-native's suites on that store.
                haystack-clickhouse-native
                # The migration from PostgreSQL to ClickHouse (haystack-server migrate-store) on both owned stores: the
                # suites of the JVM, and the command as the native executable runs it.
                haystack-both-stores-jvm haystack-migrate-store-native
                # That migration as the unit of the NixOS module, in the cut-over of a deployment under real systemd.
                haystack-migrate-store-vm;
              inherit (packages) haystack-cli;
            };
            manure = {
              inherit (checks) manure manure-backend manure-native manure-client manure-config manure-direct-jni
                manure-posix-acceptance manure-nixos-eval manure-hm-eval shared-jvm account-web-browser models-web-browser
                # The bridge's extension primitives on the produced shared library and in a static musl image.
                posix-jni-extensions
                # Manure's ClickHouse storage, which no configuration selects yet, and the engine it is built on
                # (shared/clickhouse-runtime).
                manure-clickhouse-jvm clickhouse-runtime-jvm
                manure-mongodb-jvm mongodb-runtime-jvm service-auth-mongodb-jvm retrieval-mongodb-jvm;
            };
            blabber = {
              inherit (checks) blabber blabber-jvm blabber-native blabber-contract-native blabber-browser blabber-contract-suite blabber-hm-eval blabber-hm-server blabber-proxy
                ponygirls-blabber shared-jvm account-web-browser models-web-browser
                # Blabber's ClickHouse storage, which no configuration selects yet, and the engine and the two shared
                # adapters it is built on (shared/clickhouse-runtime, shared/service-auth-clickhouse, shared/retrieval-clickhouse).
                blabber-clickhouse-jvm clickhouse-runtime-jvm service-auth-clickhouse-jvm retrieval-clickhouse-jvm
                blabber-mongodb-jvm mongodb-runtime-jvm service-auth-mongodb-jvm retrieval-mongodb-jvm;
            };
            reins = {
              inherit (checks) reins-modules reins-native ponygirls-reins ponygirls-inbox;
            };
            crossService = {
              inherit (packages) ponygirls-dev;
              inherit (checks) shared-services-modules service-accounts service-cli-hm shared-postgres shared-postgres-modules
                # The agents' texts of Haystack, Chronicle and Manure as the Home Manager modules render them together.
                agent-memory-hm-eval
                provider-credential-transports agentic-services-credentials agentic-services-hm-eval runtime-token oci-images
                service-unit-graph-vm hm-service-unit-graph-vm
                # The managed ClickHouse provider (nix/clickhouse), check for check beside the PostgreSQL provider's.
                shared-clickhouse shared-clickhouse-modules clickhouse-unit-graph-vm hm-clickhouse-unit-graph-vm clickhouse-unit-restart-policy-vm
                # Haystack on that provider under real systemd, beside the unit-graph checks of both providers.
                haystack-clickhouse-vm
                # The unit of Haystack's migration between the stores as the Home Manager stack renders it, in a user manager.
                hm-haystack-migrate-store-unit-graph-vm;
            };
            # A native Chronicle store's on-demand VM check, as its release leaf gives it (null: none).
            chronicleVm = store: (import ./nix/lib/chronicle-${store}-release.nix { inherit (pkgs) lib; }).vm {
              inherit pkgs nixpkgs; chronicleModule = self.nixosModules.chronicle;
              chronicleHmModule = self.homeManagerModules.chronicleServer; chroniclePackage = packages.chronicle;
            };
          in {
            verify-chronicle = pkgs.linkFarm "verify-chronicle" chronicle;
            verify-haystack = pkgs.linkFarm "verify-haystack" haystack;
            verify-manure = pkgs.linkFarm "verify-manure" manure;
            verify-blabber = pkgs.linkFarm "verify-blabber" blabber;
            verify-reins = pkgs.linkFarm "verify-reins" reins;
            verify-all = pkgs.linkFarm "verify-all" (chronicle // haystack // manure // blabber // reins // crossService);
            onDemand = {
              manure-vm = import ./nix/tests/manure-vm.nix {
                inherit pkgs nixpkgs;
                manureModule = self.nixosModules.manure;
                manureHmModule = self.homeManagerModules.manure;
                yoloHmModule = import ./nix/hm/yolo.nix { inherit inputs; };
                toolsHmModule = import ./nix/hm/tools.nix { inherit inputs; };
              };
              manure-portable-root = import ./nix/tests/manure-portable-root.nix { inherit pkgs; manurePackage = packages.manure; };
              # linkNew under fs.protected_hardlinks=1, as an unprivileged user of an owned VM.
              posix-jni-extensions-vm = import ./nix/tests/posix-jni-extensions-vm.nix { inherit pkgs; };
              backend-coassembly = pkgs.callPackage ./nix/tests/backend-coassembly.nix { squishLib = inputs.squish.lib; };
              # The native transfers to ClickHouse: the same runner under the same wrapper as chronicle-posix-native (Q674, Q680).
              chronicle-clickhouse-native-transfer = import ./nix/tests/chronicle-posix-native.nix {
                inherit pkgs; squishLib = inputs.squish.lib; chroniclePackage = packages.chronicle; part = "clickhouse-transfer"; };
              # Each native Chronicle store's VM check, from its own release leaf; absent while the leaf gives none:
              # `nix build .#onDemand.chronicle-mongodb-vm`, `.#onDemand.chronicle-clickhouse-vm`.
              ${if chronicleVm "mongodb" == null then null else "chronicle-mongodb-vm"} = chronicleVm "mongodb";
              ${if chronicleVm "clickhouse" == null then null else "chronicle-clickhouse-vm"} = chronicleVm "clickhouse";
            };
          });
      })) // {
        homeManagerModules.dev-llm = import ./nix/hm/dev-llm.nix { inherit inputs; };
        homeManagerModules.reins = import ./nix/hm/reins.nix;
        homeManagerModules.reinsServer = import ./nix/hm/reins-server.nix { mkReinsPackage = self.lib.mkReinsPackage; };
        homeManagerModules.chronicle = import ./nix/hm/chronicle.nix;
        homeManagerModules.chronicleServer = import ./nix/hm/chronicle-server.nix { mkChroniclePackage = self.lib.mkChroniclePackage; };
        homeManagerModules.agenticServicesServer = import ./nix/hm/agentic-services-server.nix { inherit inputs; };
        homeManagerModules.embeddingServer = import ./nix/hm/embedding-server.nix;
        homeManagerModules.haystack = import ./nix/hm/haystack.nix;
        homeManagerModules.manure = import ./nix/hm/manure.nix;
        homeManagerModules.service-postgres = import ./nix/hm/service-postgres.nix;
        nixosModules.service-postgres = import ./nix/nixos/service-postgres.nix;
        # By path: Haystack's modules import the same files (as they import the PostgreSQL provider's), and a
        # configuration that imports both a service's module and this one then has the provider once, not twice.
        homeManagerModules.service-clickhouse = { imports = [ ./nix/hm/service-clickhouse.nix ]; };
        nixosModules.service-clickhouse = { imports = [ ./nix/nixos/service-clickhouse.nix ]; };
        # OCI image packaging: `lib.oci` exposes one spec per service plus the
        # generic mkServiceImage builder (see nix/pkg/oci/default.nix).
        lib.oci = { pkgs }: pkgs.callPackage ./nix/pkg/oci/default.nix { };
        lib.mkHaystackPackage = { pkgs }: pkgs.callPackage ./nix/pkg/haystack/package.nix { squishLib = inputs.squish.lib; };
        lib.mkHaystackClientPackage = { pkgs }: pkgs.callPackage ./nix/pkg/haystack/client.nix { };
        lib.mkChronicleClientPackage = { pkgs }: pkgs.callPackage ./nix/pkg/chronicle/client.nix { };
        lib.mkManureClientPackage = { pkgs }: pkgs.callPackage ./nix/pkg/manure/client.nix { };
        lib.mkManurePackage = { pkgs }: pkgs.callPackage ./nix/pkg/manure/package.nix { squishLib = inputs.squish.lib; };
        lib.mkBlabberPackage = { pkgs }: pkgs.callPackage ./nix/pkg/blabber/package.nix { squishLib = inputs.squish.lib; };
        lib.mkReinsPackage = { pkgs }: pkgs.callPackage ./nix/pkg/reins/package.nix { squishLib = inputs.squish.lib; };
        lib.mkChroniclePackage = { pkgs }: pkgs.callPackage ./nix/pkg/chronicle/server.nix { squishLib = inputs.squish.lib; };
        lib.mkOntologyPackage = { pkgs }: pkgs.callPackage ./nix/pkg/ontology/package.nix {
          squishLib = inputs.squish.lib;
          pi-coding-agent = pkgs.callPackage ./nix/pkg/pi-coding-agent/package.nix { };
        };
        lib.mkRitesPackage = { pkgs }: pkgs.callPackage ./nix/pkg/rites/package.nix {
          squishLib = inputs.squish.lib;
          pi-coding-agent = pkgs.callPackage ./nix/pkg/pi-coding-agent/package.nix { };
        };
        nixosModules.reins = import ./nix/nixos/reins.nix { mkReinsPackage = self.lib.mkReinsPackage; };
        nixosModules.chronicle = import ./nix/nixos/chronicle.nix { mkChroniclePackage = self.lib.mkChroniclePackage; };
        nixosModules.haystack = import ./nix/nixos/haystack.nix { mkHaystackPackage = self.lib.mkHaystackPackage; };
        nixosModules.manure = import ./nix/nixos/manure.nix { mkManurePackage = self.lib.mkManurePackage; };
        nixosModules.podman = import ./nix/nixos/podman.nix;
        nixosModules.crawl4ai = import ./nix/nixos/crawl4ai.nix;
        nixosModules.crawl4ai-isolation = import ./nix/nixos/crawl4ai-isolation.nix;
      };
}

{ lib, pkgs }:
let
  tokenFile = "/run/agenix/matrix-notify";
  existingMount = ro "/srv/models";
  ro = path: { inherit path; access = "ro"; };
  mounts = config: config.smind.hm.dev.llm.yolo.mounts;
  settings = {
    enable = true;
    yolo.mounts = [ existingMount ];
    notify = {
      enable = true;
      homeserver = "https://matrix.example.org";
      roomId = "!notifications:matrix.example.org";
      inherit tokenFile;
    };
  };
  evaluate = overrides: (lib.evalModules {
    specialArgs = { inherit pkgs; };
    modules = [
      ../hm/notify.nix
      ({ lib, ... }: {
        options = {
          smind.hm.dev.llm.enable = lib.mkEnableOption "coding-agent environment";
          smind.hm.dev.llm.yolo.mounts = lib.mkOption {
            type = lib.types.listOf lib.types.attrs;
            default = [ ];
          };
          smind.hm.dev.llm.yolo.allowTmuxWindowQuery = lib.mkOption {
            type = lib.types.bool;
            default = false;
          };
          home.homeDirectory = lib.mkOption {
            type = lib.types.str;
            default = "/home/test";
          };
          home.preferXdgDirectories = lib.mkOption {
            type = lib.types.bool;
            default = false;
          };
          xdg.configHome = lib.mkOption {
            type = lib.types.str;
            default = "/home/test/.config";
          };
          assertions = lib.mkOption {
            type = lib.types.listOf lib.types.attrs;
            default = [ ];
          };
          home.packages = lib.mkOption {
            type = lib.types.listOf lib.types.package;
            default = [ ];
          };
          programs = lib.genAttrs [ "claude-code" "codex" "pi" ] (_: {
            settings = lib.mkOption {
              type = (pkgs.formats.json { }).type;
              default = { };
            };
          });
        };
      })
      { smind.hm.dev.llm = lib.recursiveUpdate settings overrides; }
    ];
  }).config;
  enabled = evaluate { };
  disabled = evaluate { notify.enable = false; };
  noToken = evaluate { notify.tokenFile = null; notify.includeTmuxWindow = true; };
  noHarness = evaluate { enable = false; notify.includeTmuxWindow = true; };
  e2ee = evaluate { notify.transport = "e2ee"; };
  e2eeRecovery = evaluate {
    notify.transport = "e2ee";
    notify.passwordFile = "/run/agenix/matrix-notify-password";
    notify.recoveryKeyFile = "/run/agenix/matrix-notify-recovery-key";
  };
  plaintextSecrets = evaluate {
    notify.passwordFile = "/run/agenix/matrix-notify-password";
    notify.recoveryKeyFile = "/run/agenix/matrix-notify-recovery-key";
  };
  testPython = pkgs.python3.withPackages (ps: [ ps.matrix-nio ps.vodozemac ps.pycryptodome ps.cachetools ps.atomicwrites ps.peewee ]);
  tmuxMetadata = evaluate { notify.includeTmuxWindow = true; };
  tmuxDisabled = evaluate { notify.enable = false; notify.includeTmuxWindow = true; };
  bodyOnPlaintext = evaluate { notify.includeMessageBody = true; };
  bodyOnE2EE = evaluate { notify.transport = "e2ee"; notify.includeMessageBody = true; };
in
assert lib.all (assertion: assertion.assertion) enabled.assertions;
assert !enabled.smind.hm.dev.llm.yolo.allowTmuxWindowQuery;
assert tmuxMetadata.smind.hm.dev.llm.yolo.allowTmuxWindowQuery;
assert !tmuxDisabled.smind.hm.dev.llm.yolo.allowTmuxWindowQuery;
assert !noToken.smind.hm.dev.llm.yolo.allowTmuxWindowQuery;
assert !noHarness.smind.hm.dev.llm.yolo.allowTmuxWindowQuery;
assert builtins.elem (ro tokenFile) (mounts enabled);
assert builtins.elem existingMount (mounts enabled);
assert mounts disabled == [ existingMount ];
assert mounts noToken == [ existingMount ];
assert !(lib.all (assertion: assertion.assertion) noToken.assertions);
assert mounts noHarness == [ existingMount ];
assert enabled.programs.codex.settings.hooks.UserPromptSubmit != [ ];
assert enabled.programs.codex.settings.hooks.state."/home/test/.codex/config.toml:user_prompt_submit:0:0".trusted_hash or null != null;
assert enabled.programs.claude-code.settings.hooks.UserPromptSubmit != [ ];
assert builtins.elem { path = "/home/test/.local/share/agent-notify-matrix"; access = "rw"; } (mounts e2ee);
assert builtins.elem existingMount (mounts e2ee);
assert !(lib.all (assertion: assertion.assertion) bodyOnPlaintext.assertions);
assert lib.all (assertion: assertion.assertion) bodyOnE2EE.assertions;
assert lib.all (path:
  builtins.elem (ro path) (mounts e2eeRecovery)
  && !(builtins.elem (ro path) (mounts e2ee))
  && !(builtins.elem (ro path) (mounts plaintextSecrets))
) [ "/run/agenix/matrix-notify-password" "/run/agenix/matrix-notify-recovery-key" ];
pkgs.runCommandLocal "notify-module-test" {
  nativeBuildInputs = [ testPython pkgs.nodejs pkgs.bash pkgs.tmux ];
  NOTIFY_TEST_TMUX = "${pkgs.tmux}/bin/tmux";
  NOTIFY_PI_EXTENSION = builtins.head enabled.programs.pi.settings.extensions;
  NOTIFY_CODEX_HOOKS = builtins.toJSON enabled.programs.codex.settings.hooks.UserPromptSubmit;
  NOTIFY_CODEX_TRUST = builtins.toJSON enabled.programs.codex.settings.hooks.state;
} ''
  export PYTHONDONTWRITEBYTECODE=1
  export XDG_CACHE_HOME=$TMPDIR/cache
  python3 -c "import Crypto, vodozemac, nio"
  python3 -m unittest discover -s ${../pkg/agent-notify} -p '*_test.py'
  node --test ${../pkg/agent-notify/pi.test.mjs}
  python3 - <<'PYEOF'
import hashlib, json, os
# Codex hook trust, as implemented by codex-rs 0.164.0 (verified against a
# live `codex` trust approval): trusted_hash is sha256 over the canonical
# JSON of {event_name, hooks:[{type,command,timeout,async}]} with sorted
# keys and compact separators, None fields omitted, timeout defaulting to
# 600 and the matcher dropped for user_prompt_submit. The state key is
# <user config.toml path>:<event label>:<group>:<handler>.
trust = json.loads(os.environ["NOTIFY_CODEX_TRUST"])
hooks = json.loads(os.environ["NOTIFY_CODEX_HOOKS"])
assert list(trust) != []
for gi, group in enumerate(hooks):
    for hi, handler in enumerate(group["hooks"]):
        key = f"/home/test/.codex/config.toml:user_prompt_submit:{gi}:{hi}"
        assert key in trust, f"missing trust entry for {key}"
        identity = {
            "event_name": "user_prompt_submit",
            "hooks": [{
                "type": handler["type"],
                "command": handler["command"],
                "timeout": handler.get("timeout") or 600,
                "async": handler.get("async") or False,
            }],
        }
        if handler.get("statusMessage") is not None:
            identity["hooks"][0]["statusMessage"] = handler["statusMessage"]
        expected = "sha256:" + hashlib.sha256(
            json.dumps(identity, sort_keys=True, separators=(",", ":")).encode()
        ).hexdigest()
        assert trust[key]["trusted_hash"] == expected, f"trust hash mismatch for {key}"
print("codex hook trust verified")
PYEOF
  touch $out
''

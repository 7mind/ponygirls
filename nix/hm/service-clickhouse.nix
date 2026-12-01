{ config, lib, pkgs, ... }:
let
  cfg = config.ponygirls.serviceClickhouse;
  policy = import ../clickhouse/policy.nix { inherit lib pkgs cfg; };
in {
  imports = [ ../clickhouse/options.nix ];
  config = lib.mkMerge [
    { ponygirls.serviceClickhouse.stateDirectory = lib.mkDefault "${config.xdg.stateHome}/ponygirls-clickhouse"; }
    (lib.mkIf cfg.enable {
      ponygirls.serviceClickhouse.manifestFile = policy.manifest;
      assertions = [{ assertion = pkgs.stdenv.hostPlatform.isLinux; message = "The HM shared ClickHouse adapter requires Linux/systemd. All HM services share the Unix owner's trust boundary: a user's privileges in ClickHouse do NOT isolate secrets from same-UID processes."; }];
      systemd.user.services = {
        ponygirls-clickhouse = {
          Unit = {
            Description = "Managed single-node ClickHouse (HM common-UID trust boundary)";
            # A server that dies right after it became ready is started again at once (below), round after round,
            # and each such start costs two start requests. More requests than the burst in the interval end that: the
            # unit fails (`start-limit-hit`) and waits for an operator. The retry of a start attempt that fails makes
            # one request in RestartSec (5 s), at most 13 in 60 s, and is never to be ended, since its cause may pass:
            # the limit lies above it, with room for an operator's own restarts (nix/clickhouse/README.md, "Lifecycle").
            StartLimitIntervalSec = policy.startLimit.startLimitIntervalSec;
            StartLimitBurst = policy.startLimit.startLimitBurst;
          };
          Service = {
            # The server tells systemd when it listens: a database unit starts against a server that answers.
            Type = "notify";
            ExecStart = policy.start;
            Restart = "on-failure";
            RestartSec = 5;
            # A start attempt that failed and will be tried again does not pass through `failed`: the start jobs of
            # the keys' units, and of what requires those, stay queued and run when an attempt succeeds. Without
            # this the first failed attempt ends them (`dependency`), and the attempt that succeeds starts the
            # server alone.
            RestartMode = "direct";
            # That mode also keeps a death of the server from those units: systemd then restarts the server alone.
            # So whenever the server's process has ended, every key's unit that is up or starting is restarted (and
            # with it, by its `Requires`, what requires that key): stopped at once, started again after the server.
            # A unit that is down, by hand or after a stop of the server, is left down.
            ExecStopPost = "-${pkgs.systemd}/bin/systemctl --user --no-block try-restart ponygirls-clickhouse-database-*.service";
            # What the provider's script refuses (a state root that is not its own) is not tried again: it exits 1.
            RestartPreventExitStatus = 1;
            UMask = "0077";
            # A store of any size loads before it listens: the server says when, not a bound chosen here.
            TimeoutStartSec = "infinity";
            TimeoutStopSec = 120;
            NoNewPrivileges = true;
          };
          Install.WantedBy = [ "default.target" ];
        };
      } // lib.mapAttrs' (key: _: lib.nameValuePair "ponygirls-clickhouse-database-${key}" {
        Unit = {
          Description = "Provision the ${key} ClickHouse database and its restricted user (not app startup)";
          After = [ "ponygirls-clickhouse.service" ];
          Requires = [ "ponygirls-clickhouse.service" ];
          # No start limit of its own: a key's unit is restarted with every restart of the server, and the rounds of a
          # server that keeps dying are bounded by the server's limit. systemd's default here (5 starts in 10 s) would
          # end the key's unit first, with the server left running or still being restarted.
          StartLimitIntervalSec = 0;
        };
        Service = { Type = "oneshot"; ExecStart = policy.provision key; RemainAfterExit = true; UMask = "0077"; TimeoutStartSec = 180; };
        Install.WantedBy = [ "default.target" ];
      }) cfg.databases;
    })
  ];
}

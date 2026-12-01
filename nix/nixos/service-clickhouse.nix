{ config, lib, pkgs, ... }:
let
  cfg = config.ponygirls.serviceClickhouse;
  # The system user of the server and of the units that provision: the owner of the state root, and the identity a
  # loaded systemd credential is bound to (nix/clickhouse/provider.py).
  owner = "ponygirls-clickhouse";
  policy = import ../clickhouse/policy.nix { inherit lib pkgs cfg owner; };
in {
  imports = [ ../clickhouse/options.nix ];
  config = lib.mkMerge [
    { ponygirls.serviceClickhouse.stateDirectory = lib.mkDefault "/var/lib/ponygirls-clickhouse"; }
    (lib.mkIf cfg.enable {
      ponygirls.serviceClickhouse.manifestFile = policy.manifest;
      # A unit of this provider's own, not NixOS's `services.clickhouse`: that module starts from the package's sample
      # configuration (five listeners, a passwordless administrator `default`, sample clusters, log tables) and can only
      # be subtracted from, release by release, while this provider's configuration is the whole of what the server
      # reads and is the one its checks ran. The two do not touch: other unit, user, state root and port.
      users.users.${owner} = { isSystemUser = true; group = owner; description = "Managed ClickHouse provider"; };
      users.groups.${owner} = { };
      systemd.tmpfiles.rules = [ "d ${cfg.stateDirectory} 0700 ${owner} ${owner} -" ];
      systemd.services = {
        ponygirls-clickhouse = {
          description = "Managed single-node ClickHouse";
          wantedBy = [ "multi-user.target" ];
          after = [ "network.target" ];
          # A server that dies right after it became ready is started again at once (below), round after round,
          # and each such start costs two start requests. More requests than the burst in the interval end that: the
          # unit fails (`start-limit-hit`) and waits for an operator. The retry of a start attempt that fails makes
          # one request in RestartSec (5 s), at most 13 in 60 s, and is never to be ended, since its cause may pass:
          # the limit lies above it, with room for an operator's own restarts (nix/clickhouse/README.md, "Lifecycle").
          inherit (policy.startLimit) startLimitIntervalSec startLimitBurst;
          serviceConfig = {
            # The server tells systemd when it listens: a database unit starts against a server that answers.
            Type = "notify";
            User = owner;
            Group = owner;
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
            ExecStopPost = "-+${config.systemd.package}/bin/systemctl --no-block try-restart ponygirls-clickhouse-database-*.service";
            # What the provider's script refuses (a state root that is not its own) is not tried again: it exits 1.
            RestartPreventExitStatus = 1;
            UMask = "0077";
            # A store of any size loads before it listens: the server says when, not a bound chosen here.
            TimeoutStartSec = "infinity";
            TimeoutStopSec = 120;
            NoNewPrivileges = true;
            ProtectSystem = "strict";
            ProtectHome = true;
            PrivateTmp = true;
            PrivateDevices = true;
            # The state root is all the server writes: it exists (tmpfiles) before the unit's namespace is set up.
            ReadWritePaths = [ cfg.stateDirectory ];
          };
        };
      } // lib.mapAttrs' (key: d: lib.nameValuePair "ponygirls-clickhouse-database-${key}" {
        description = "Provision the ${key} ClickHouse database and its restricted user (not app startup)";
        after = [ "ponygirls-clickhouse.service" ];
        requires = [ "ponygirls-clickhouse.service" ];
        wantedBy = [ "multi-user.target" ];
        # No start limit of its own: a key's unit is restarted with every restart of the server, and the rounds of a
        # server that keeps dying are bounded by the server's limit. systemd's default here (5 starts in 10 s) would
        # end the key's unit first, with the server left running or still being restarted.
        startLimitIntervalSec = 0;
        serviceConfig = {
          Type = "oneshot";
          User = owner;
          Group = owner;
          ExecStart = if d.createPassword then policy.provision key else policy.provisionSystemd key;
          RemainAfterExit = true;
          UMask = "0077";
          LoadCredential = lib.optional (!d.createPassword) "database-password:${d.passwordFile}";
          Environment = lib.optional (!d.createPassword) "PONYGIRLS_PASSWORD_FILE=%d/database-password";
          TimeoutStartSec = 180;
        };
      }) cfg.databases;
    })
  ];
}

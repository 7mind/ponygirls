# Host-side bridge filter for a Crawl4AI container. Import this on the host
# that owns the veth, not inside the container.
#
# Bridged frames do not traverse the host iptables FORWARD chain unless
# br_netfilter is loaded, so this nftables bridge table is the boundary: a
# root process inside the container can flush its own firewall and still
# cannot open new connections to the addresses this table denies.
#
# Residual: ARP on the bridge segment is not filtered (the gateway MAC is not
# known here). A public destination that a router DNATs back to an internal
# host is not covered.
{
  config,
  lib,
  pkgs,
  ...
}:
let
  cfg = config.smind.services.crawl4ai.isolation;

  ipv4Destination = lib.types.addCheck lib.types.str (
    value:
    let
      parts = builtins.match "([0-9]{1,3})\\.([0-9]{1,3})\\.([0-9]{1,3})\\.([0-9]{1,3})(/([0-9]{1,2}))?" value;
    in
    parts != null
    && lib.all (octet: lib.toInt octet <= 255) (lib.take 4 parts)
    && (builtins.elemAt parts 5 == null || lib.toInt (builtins.elemAt parts 5) <= 32)
  ) // {
    name = "IPv4 address or CIDR";
    description = "IPv4 address, optionally with a prefix length";
  };

  # A verdict for new connections to the given destinations; nothing when the
  # list is empty, because nft rejects an empty anonymous set.
  daddrRule = verdict: destinations:
    "iifname \"${cfg.interface}\" ip daddr { ${lib.concatStringsSep ", " destinations} } ${verdict}";

  # Forwarded frames in evaluation order: an allowed destination is accepted
  # before the deny rule that covers it.
  forwardRules =
    [
      ''iifname "${cfg.interface}" ct state established,related accept''
      ''iifname "${cfg.interface}" udp dport 67 accept''
    ]
    ++ lib.optional (cfg.allowedDestinations != [ ]) (daddrRule "accept" cfg.allowedDestinations)
    ++ lib.optional (cfg.deniedDestinations != [ ]) (daddrRule "drop" cfg.deniedDestinations)
    ++ [ ''iifname "${cfg.interface}" ether type ip6 drop'' ];

  ruleset = ''
    table bridge crawl4ai_isolation {
      chain input {
        type filter hook input priority filter; policy accept;
        iifname "${cfg.interface}" ct state established,related accept
        iifname "${cfg.interface}" drop
      }

      chain forward {
        type filter hook forward priority filter; policy accept;
    ${lib.concatMapStringsSep "\n" (rule: "    " + rule) forwardRules}
      }
    }
  '';

  rules = pkgs.writeText "crawl4ai-isolation.nft" ruleset;
in
{
  options.smind.services.crawl4ai.isolation = {
    enable = lib.mkEnableOption ''
      host-side bridge filtering that stops the Crawl4AI container from
      opening new connections to local or non-global addresses, including
      the host
    '';

    interface = lib.mkOption {
      type = lib.types.str;
      default = "ve-crawl4ai";
      description = ''
        Host-side veth of the container (`ve-<container name>`). NixOS
        containers name this interface from the container name, truncated
        to 15 characters.
      '';
    };

    containerUnit = lib.mkOption {
      type = lib.types.str;
      default = "container@crawl4ai.service";
      description = ''
        systemd unit that starts the container. NixOS declarative
        containers are container@<name>.service. This unit is ordered
        after the filter with Before= and requiredBy, which adds a
        .requires symlink. Do not define systemd.services for that
        name here: a partial definition is a unit with no ExecStart.
        Do not install a drop-in through environment.etc either:
        /etc/systemd/system is a symlink, and mkdir of a subdirectory
        follows it into the read-only unit package.
      '';
    };

    allowedDestinations = lib.mkOption {
      type = lib.types.listOf ipv4Destination;
      default = [ ];
      description = ''
        IPv4 destinations the container may open new connections to even
        when {option}`deniedDestinations` covers them: the accept rule is
        evaluated first. The host itself stays unreachable whatever this
        list holds, because frames aimed at the host are dropped in the
        bridge input chain.
      '';
    };

    deniedDestinations = lib.mkOption {
      type = lib.types.listOf ipv4Destination;
      default = [
        "0.0.0.0/8"
        "10.0.0.0/8"
        "100.64.0.0/10"
        "127.0.0.0/8"
        "169.254.0.0/16"
        "172.16.0.0/12"
        "192.0.0.0/24"
        "192.0.2.0/24"
        "192.168.0.0/16"
        "198.18.0.0/15"
        "198.51.100.0/24"
        "203.0.113.0/24"
        "224.0.0.0/4"
        "240.0.0.0/4"
      ];
      description = ''
        IPv4 destinations the container may not open new connections to:
        by default the IANA special-purpose ranges. An empty list denies
        nothing. IPv6 from the container is always dropped, and this
        option does not change that.
      '';
    };
  };

  config = lib.mkIf cfg.enable {
    boot.kernelModules = [ "nf_conntrack_bridge" ];

    systemd.services.crawl4ai-isolation = {
      description = "Crawl4AI container egress isolation";
      wantedBy = [ "multi-user.target" ];
      before = [ cfg.containerUnit ];
      requiredBy = [ cfg.containerUnit ];
      serviceConfig = {
        Type = "oneshot";
        RemainAfterExit = true;
        ExecStartPre = [
          "${pkgs.kmod}/bin/modprobe nf_conntrack_bridge"
          "-${pkgs.nftables}/bin/nft delete table bridge crawl4ai_isolation"
        ];
        ExecStart = "${pkgs.nftables}/bin/nft -f ${rules}";
        ExecStop = "${pkgs.nftables}/bin/nft delete table bridge crawl4ai_isolation";
      };
    };
  };
}

# Blabber client for Pi: the connection defaults that the ponygirls-blabber
# extension reads (`blabber.json` in Pi's agent directory; see the extension's
# README, "Connection settings") and the sandbox registration of the token
# file. Paths only: the token is a runtime file and never enters the store.
#
# The assertions admit a subset of the endpoints the extension accepts, so the
# module cannot render a file the extension refuses; what depends on the token
# (an endpoint that contains it) is checked by the extension at runtime.
{ config
, lib
, pkgs
, ...
}:
let
  cfg = config.smind.hm.dev.llm.blabber;
  maxEndpointChars = 2048;
  maxPort = 65535;
  loopbackHosts = [ "127.0.0.1" "[::1]" "localhost" ];
  loopbackSuffix = ".localhost";

  # A DNS name whose last label starts with a letter (so the URL parser never
  # takes it for an IPv4 number) and no label starts with xn-- (the parser
  # refuses invalid IDNA labels), a dotted-decimal IPv4 address, or [::1].
  label = "[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?";
  lastLabel = "[A-Za-z]([A-Za-z0-9-]*[A-Za-z0-9])?";
  octet = "(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])";
  hostPattern = "((${label}[.])*${lastLabel}[.]?|${octet}([.]${octet}){3}|[[]::1[]])";
  endpointMatch = builtins.match
    "([hH][tT][tT][pP][sS]?)://${hostPattern}(:(0|[1-9][0-9]{0,4}))?((/[A-Za-z0-9._~-]*)*)"
    cfg.url;
  scheme = lib.toLower (builtins.elemAt endpointMatch 0);
  host = lib.toLower (builtins.elemAt endpointMatch 1);
  port = builtins.elemAt endpointMatch 9;
  idnaLabelPrefix = "xn--";
  endpointShaped = endpointMatch != null
    && builtins.stringLength cfg.url <= maxEndpointChars
    && (port == null || lib.toInt port <= maxPort)
    && !(lib.any (lib.hasPrefix idnaLabelPrefix) (lib.splitString "." host));
  loopback = builtins.elem host loopbackHosts || lib.hasSuffix loopbackSuffix host;

  runtimeFile = path: lib.hasPrefix "/" path
    && path != builtins.storeDir
    && !(lib.hasPrefix "${builtins.storeDir}/" path)
    && builtins.match "[^[:cntrl:]]*" path != null;
  normalForm = path: lib.hasPrefix "/" path
    && lib.all (segment: segment != "" && segment != "." && segment != "..")
      (lib.splitString "/" (lib.removePrefix "/" path));
  nixRoot = "/nix";
  underNixRoot = path: path == nixRoot || lib.hasPrefix "${nixRoot}/" path;

  # Named profiles of the yolo launcher (Linux and Darwin) share only the Pi
  # files listed in piSharedAssets.
  launcherInUse = config.smind.hm.dev.llm.enable
    && (pkgs.stdenv.hostPlatform.isLinux || pkgs.stdenv.hostPlatform.isDarwin);
  settingsFile = "blabber.json";
in
{
  options.smind.hm.dev.llm.blabber = {
    enable = lib.mkOption {
      type = lib.types.bool;
      default = false;
      description = ''
        Write the Blabber connection defaults of Pi's ponygirls-blabber
        extension and register the token file with the yolo sandbox. Named
        sandbox profiles take Pi's files from the default agent directory
        only, so a nondefault programs.pi.configDir leaves them without the
        settings file.
      '';
    };
    url = lib.mkOption {
      type = lib.types.str;
      example = "https://blabber.example";
      description = ''
        Blabber endpoint, written to `blabber.json` as `endpoint`. It is
        https:// (or http:// to 127.0.0.1, [::1], localhost or *.localhost,
        or to any host with allowInsecureHttp), then a DNS name whose last
        label starts with a letter and no label with xn--, a dotted-decimal
        IPv4 address or [::1], an optional port, and an optional path of
        segments made of letters, digits and . _ ~ -, at most 2048
        characters in all. This is deliberately narrower than what the
        extension accepts, so that the module never writes an endpoint the
        extension refuses.
      '';
    };
    tokenFile = lib.mkOption {
      type = lib.types.str;
      example = "/run/user/1000/secrets/blabber.token";
      description = ''
        Absolute runtime path of the file holding the 43-character bearer
        token, outside the Nix store; never the token itself. Also registered
        with the yolo sandbox as BLABBER_TOKEN_FILE, which validates it at every
        launch: a missing or malformed file fails every sandbox launch, so
        provision the file before enabling the module.
      '';
    };
    allowInsecureHttp = lib.mkOption {
      type = lib.types.bool;
      default = false;
      description = "Permit a plain http: endpoint to a host other than loopback.";
    };
  };

  config = lib.mkIf cfg.enable {
    assertions = [
      {
        assertion = config.smind.hm.dev.llm.enable;
        message = "smind.hm.dev.llm.blabber requires dev.llm.enable.";
      }
      {
        assertion = !(lib.hasInfix "@" cfg.url);
        message = "smind.hm.dev.llm.blabber.url must not carry credentials.";
      }
      {
        assertion = !(lib.hasInfix "?" cfg.url || lib.hasInfix "#" cfg.url);
        message = "smind.hm.dev.llm.blabber.url must not carry a query or a fragment.";
      }
      {
        assertion = !(lib.hasInfix "%" cfg.url);
        message = "smind.hm.dev.llm.blabber.url must not contain a percent sign: it is an origin with an optional plain path prefix.";
      }
      {
        assertion = endpointShaped;
        message = "smind.hm.dev.llm.blabber.url must be an http(s) URL of at most ${toString maxEndpointChars} characters naming a DNS host without ${idnaLabelPrefix} labels, a dotted IPv4 address or [::1], an optional port up to ${toString maxPort} and an optional path of [A-Za-z0-9._~-] segments; runtime performs full URL validation.";
      }
      {
        assertion = !endpointShaped || scheme == "https" || loopback || cfg.allowInsecureHttp;
        message = "smind.hm.dev.llm.blabber.url may use plain http only to 127.0.0.1, [::1], localhost or *.localhost, or with allowInsecureHttp = true.";
      }
      {
        assertion = runtimeFile cfg.tokenFile;
        message = "smind.hm.dev.llm.blabber.tokenFile must be an absolute runtime file path outside /nix/store without control characters, never a token value.";
      }
      {
        assertion = !(builtins.hasContext cfg.tokenFile);
        message = "smind.hm.dev.llm.blabber.tokenFile carries Nix store context: it was interpolated from a path of the configuration, which copies the token into the store; give the runtime path as a plain string.";
      }
      {
        assertion = !(underNixRoot cfg.tokenFile);
        message = "smind.hm.dev.llm.blabber.tokenFile must not be under ${nixRoot}: the Linux sandbox launcher does not bind ${nixRoot} paths, and no runtime credential belongs there.";
      }
      {
        assertion = normalForm cfg.tokenFile;
        message = "smind.hm.dev.llm.blabber.tokenFile must be in normal form: no empty, . or .. segment and no trailing slash.";
      }
      {
        assertion = !launcherInUse || builtins.elem settingsFile config.smind.hm.dev.llm.yolo.piSharedAssets;
        message = "smind.hm.dev.llm.blabber requires smind.hm.dev.llm.yolo.piSharedAssets to contain ${settingsFile}: otherwise named sandbox profiles get BLABBER_TOKEN_FILE and no endpoint.";
      }
    ];

    home.file."${config.programs.pi.configDir}/${settingsFile}".text = builtins.toJSON {
      version = 1;
      endpoint = cfg.url;
      inherit (cfg) tokenFile allowInsecureHttp;
    };

    smind.hm.dev.llm.yolo.validatedSessionVariables.BLABBER_TOKEN_FILE = cfg.tokenFile;
  };
}

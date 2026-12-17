{ lib }:
let
  # These names also travel through systemd directives and HM's shell exports.
  absolute = path: lib.hasPrefix "/" path && lib.all
    (part: part != "." && part != ".." && builtins.match "[A-Za-z0-9._+@=,-]+" part != null)
    (lib.splitString "/" (lib.removePrefix "/" path));
  runtime = path: absolute path && !(builtins.hasContext path)
    && path != builtins.storeDir && !(lib.hasPrefix "${builtins.storeDir}/" path);
  checked = what: admits: value: if admits value then value else throw "Reins: ${what}";
  runtimeFile = checked "expected an absolute, normalized runtime file path outside the Nix store" runtime;
  host = name:
    let
      parts = lib.splitString "." name;
      label = part: builtins.match "[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?" part != null;
      octet = part: builtins.match "(0|[1-9][0-9]{0,2})" part != null && lib.toInt part <= 255;
    in (builtins.length parts == 4 && lib.all octet parts)
      || (builtins.stringLength name <= 253 && lib.all label parts
        && builtins.match "[a-z].*" (lib.last parts) != null);
  validPort = port: port == null || lib.toInt port <= 65535;
  origin = allowDemo: url:
    let
      parsed = builtins.match "(https?)://([^/:]+|[[]::1[]])(:([1-9][0-9]{0,4}))?" url;
      scheme = builtins.elemAt parsed 0;
      name = builtins.elemAt parsed 1;
      port = builtins.elemAt parsed 3;
    in parsed != null && validPort port && (
      if scheme == "https" then host name && port != "443"
      else allowDemo && builtins.elem name [ "127.0.0.1" "[::1]" ]);
  jdbc = url:
    let
      parsed = builtins.match "jdbc:postgresql://([^/:]+|[[]::1[]])(:([1-9][0-9]{0,4}))?/[A-Za-z0-9_.-]+" url;
      name = builtins.elemAt parsed 0;
    in parsed != null && (host name || name == "[::1]") && validPort (builtins.elemAt parsed 2);
in {
  inherit absolute runtime checked runtimeFile host origin jdbc;
  port = lib.types.ints.between 1 65535;
}

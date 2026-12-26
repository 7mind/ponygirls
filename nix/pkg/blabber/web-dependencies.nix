# Locked npm dependencies of the Blabber dashboard (blabber/web/package-lock.json).
{ lib, fetchNpmDeps }:
fetchNpmDeps {
  name = "blabber-web-npm-dependencies";
  src = lib.fileset.toSource {
    root = ../../../blabber/web;
    fileset = lib.fileset.unions [ ../../../blabber/web/package.json ../../../blabber/web/package-lock.json ];
  };
  hash = "sha256-0sdpE1DY0GdTne5ebpEwq/+65P+uKXMsYtZiMR02BoA=";
}

# Locked npm dependencies of the Blabber dashboard (blabber/web/package-lock.json).
{ lib, fetchNpmDeps }:
fetchNpmDeps {
  name = "blabber-web-npm-dependencies";
  src = lib.fileset.toSource {
    root = ../../../blabber/web;
    fileset = lib.fileset.unions [ ../../../blabber/web/package.json ../../../blabber/web/package-lock.json ];
  };
  hash = "sha256-TYYDlk+DEi5+D1g9pDBTnGOYZ/KX/iR3X/OUXTAs3gU=";
}

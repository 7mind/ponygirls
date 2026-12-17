{ buildNpmPackage, lib, nodejs_24 }:
buildNpmPackage {
  pname = "pi-inbox-postgres-driver";
  version = "0.1.0";
  nodejs = nodejs_24;
  src = lib.fileset.toSource {
    root = ./.;
    fileset = lib.fileset.unions [ ./package.json ./package-lock.json ];
  };
  npmDepsHash = "sha256-6eXeBCpe8a/NbVu0WVxxo+mhCl53smW7nD7orB1aVRk=";
  dontNpmBuild = true;
  installPhase = ''
    mkdir -p "$out"
    cp -r node_modules "$out/"
  '';
}

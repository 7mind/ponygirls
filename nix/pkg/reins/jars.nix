{ pkgs, callPackage, runCommand, writeText, squishLib, tools, web }:
let
  src = callPackage ./source.nix { };
  dependencies = squishLib.mkCoursierCache { inherit pkgs; lockfilePath = ../../../reins/deps.lock.json; };
  repositories = writeText "reins-sbt-offline-repositories" ''
    [repositories]
    maven-offline: file://${dependencies}/https/repo.maven.apache.org/maven2/
  '';
  setup = squishLib.mkSbtSetup { inherit pkgs; coursierCache = dependencies; jdk = tools.graal; };
in runCommand "reins-server-jars" {
  nativeBuildInputs = [ tools.graal ];
  JAVA_HOME = tools.graal;
  LANG = "C.UTF-8";
  LC_ALL = "C.UTF-8";
} ''
  cp -r ${src} source
  chmod -R u+w source
  cd source/reins
  mkdir -p web/dist
  cp -r ${web}/share/reins/web web/dist/reins-web
  ${setup.setupScript}
  read -r -a sbtOpts <<< "$SBT_OPTS"
  java "''${sbtOpts[@]}" -Dsbt.supershell=false -Dsbt.ci=true -Dsbt.server.autostart=false \
    -Dsbt.override.build.repos=true -Dsbt.repository.config=${repositories} \
    -Dsbt.global.base="$HOME/.sbt/global" -Dsbt.ivy.home="$HOME/.ivy2" -Dcoursier.cache="$COURSIER_CACHE" \
    -jar ${tools.launcher} stageServer
  install -Dm644 -t "$out/lib" target/server/lib/*.jar
''

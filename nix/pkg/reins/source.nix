{ lib }:
lib.fileset.toSource {
  root = ../../..;
  fileset = lib.fileset.unions [
    ../../../reins/build.sbt
    ../../../reins/project/build.properties
    ../../../reins/generated/scala
    ../../../reins/src/main
    ../../../shared/baboon-runtime/src/main/scala
    ../../../shared/account-wire/generated/scala
    ../../../shared/lossless-json/src/main/scala
    ../../../shared/service-auth/src/main/scala
    ../../../shared/service-runtime/src/main/scala
    ../../../shared/service-runtime/src/main/resources
  ];
}

{ lib, buildGoModule }:
buildGoModule {
  pname = "reins-tsnet";
  version = "0.1.0";
  src = lib.cleanSource ../../../reins/tsnet;
  vendorHash = "sha256-PmDPlqp7Djdj4ny3Wmq7QF0uiMhCrXcwHKFq4laDiqU=";
  tags = [ "ts_omit_logtail" ];
  env.CGO_ENABLED = 0;
  postInstall = ''
    mv "$out/bin/tsnet" "$out/bin/reins-tsnet"
  '';
  meta.mainProgram = "reins-tsnet";
}

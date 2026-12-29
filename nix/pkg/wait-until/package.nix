{ lib, stdenv, python3, python3Packages }:
python3Packages.buildPythonApplication {
  pname = "wait-until";
  version = "0.1.0";
  pyproject = true;
  src = lib.fileset.toSource {
    root = ./.;
    fileset = lib.fileset.unions [ ./pyproject.toml ./src ./tests ];
  };
  build-system = [ python3Packages.setuptools ];

  doInstallCheck = true;
  installCheckPhase = ''
    runHook preInstallCheck
    export PATH="$out/bin:$PATH"
    export PYTHONPATH="$out/${python3.sitePackages}"
    ${python3}/bin/python tests/run.py tests
    ${lib.optionalString stdenv.hostPlatform.isLinux ''
      ${python3}/bin/python tests/run.py tests/linux
    ''}
    runHook postInstallCheck
  '';

  meta = {
    description = "Wait for a command to report a terminal state";
    mainProgram = "wait-until";
  };
}

{ runCommand, typescript }:
runCommand "ponygirls-reins-api" {
  nativeBuildInputs = [ typescript ];
  src = ../../../reins/generated/typescript;
} ''
  cp -r "$src" source
  chmod -R u+w source
  cd source
  printf '%s\n' '{"name":"@ponygirls/reins-api","type":"module","exports":{"./*":"./*"}}' > package.json
  tsc --target ES2022 --module NodeNext --moduleResolution NodeNext --strict --skipLibCheck \
    --declaration --rootDir . --outDir "$out" \
    reins/api/ClientFrame.ts reins/api/ServerFrame.ts reins/api/VersionInfo.ts
  cp package.json "$out/package.json"
''

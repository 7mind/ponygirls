# The Chronicle collector's redaction rules, compiled as they are for the session index, with the digest of
# their sources: an index records which rules its texts were redacted by.
{ runCommand, typescript }:
runCommand "ponygirls-chronicle-privacy" {
  nativeBuildInputs = [ typescript ];
  privacy = ../../../chronicle/collector/src/privacy.ts;
  domain = ../../../chronicle/collector/src/domain.ts;
} ''
  mkdir source
  cp $privacy source/privacy.ts
  cp $domain source/domain.ts
  cd source
  printf '%s\n' '{"name":"@ponygirls/chronicle-privacy","version":"0.1.0","type":"module","exports":{"./*":"./*"}}' > package.json
  digest=$(cat privacy.ts domain.ts | sha256sum | cut -d' ' -f1)
  printf 'export const SOURCES_SHA256: string = "%s";\n' "$digest" > identity.ts
  # The collector's own build checks these files' types, with the declarations of Node that are not here.
  tsc --target ES2022 --module NodeNext --moduleResolution NodeNext --noCheck --rewriteRelativeImportExtensions \
    --declaration --rootDir . --outDir "$out" privacy.ts domain.ts identity.ts
  cp package.json "$out/package.json"
''

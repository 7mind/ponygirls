# Compile the authoritative generated Blabber codecs once for extension consumers.
{ runCommand, typescript }:
runCommand "ponygirls-blabber-api" {
  nativeBuildInputs = [ typescript ];
  src = ../../../blabber/generated/typescript;
} ''
  cp -r $src source
  chmod -R u+w source
  cd source
  printf '%s\n' '{"name":"@ponygirls/blabber-api","version":"0.1.0","type":"module","exports":{"./*":"./*"}}' > package.json
  # Every root DTO of the client; their members (Message, Participant, RoomInfo, the enums) follow by import.
  tsc --target ES2022 --module NodeNext --moduleResolution NodeNext --strict --skipLibCheck \
    --declaration --rootDir . --outDir "$out" \
    blabber/api/VersionInfo.ts blabber/api/Failure.ts blabber/api/Ack.ts \
    blabber/api/AttachRequest.ts blabber/api/AttachResult.ts blabber/api/DetachRequest.ts \
    blabber/api/PostRequest.ts blabber/api/PostResult.ts \
    blabber/api/PullRequest.ts blabber/api/PullResult.ts \
    blabber/api/HistoryRequest.ts blabber/api/HistoryResult.ts \
    blabber/api/RosterRequest.ts blabber/api/RosterResult.ts
  cp package.json "$out/package.json"
''

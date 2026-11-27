# Compile the authoritative generated Blabber codecs once for extension consumers.
{ runCommand, typescript }:
runCommand "ponygirls-blabber-api" {
  nativeBuildInputs = [ typescript ];
  src = ../../../blabber/generated/typescript;
} ''
  cp -r $src source
  chmod -R u+w source
  cd source
  printf '%s\n' '{"name":"@ponygirls/blabber-api","version":"0.2.0","type":"module","exports":{"./*":"./*"}}' > package.json
  # Every root DTO of a client, and VersionInfo, the body of GET /api/versions; their members (Message,
  # Participant, RoomInfo, RoomEntry, SearchHit, the enums) follow by import. Limits, a member of Identity, is listed
  # too: a client words its texts and pre-checks with it (ruling R26).
  tsc --target ES2022 --module NodeNext --moduleResolution NodeNext --strict --skipLibCheck \
    --declaration --rootDir . --outDir "$out" \
    blabber/api/VersionInfo.ts blabber/api/Failure.ts blabber/api/Identity.ts blabber/api/Limits.ts blabber/api/Ack.ts \
    blabber/api/RoomsResult.ts \
    blabber/api/AttachRequest.ts blabber/api/AttachResult.ts blabber/api/DetachRequest.ts \
    blabber/api/JoinRequest.ts blabber/api/JoinResult.ts blabber/api/LeaveRequest.ts \
    blabber/api/PostRequest.ts blabber/api/SayRequest.ts blabber/api/PostResult.ts \
    blabber/api/PullRequest.ts blabber/api/PullResult.ts \
    blabber/api/MarkReadRequest.ts blabber/api/MarkReadResult.ts \
    blabber/api/HistoryRequest.ts blabber/api/HistoryResult.ts \
    blabber/api/RosterRequest.ts blabber/api/RosterResult.ts \
    blabber/api/ArchiveRequest.ts blabber/api/ArchiveResult.ts \
    blabber/api/SearchRequest.ts blabber/api/SearchResult.ts blabber/api/SearchCapabilities.ts \
    blabber/api/LiveFrame.ts
  cp package.json "$out/package.json"
''

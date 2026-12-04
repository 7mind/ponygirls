---
name: haystack-github-accounting
description: >-
  Record a GitHub issue or pull request in Haystack. Use immediately after
  filing one with the account authenticated in this session, when you meet an
  existing issue or pull request of that account that bears on the work, and
  when asked what has been filed upstream. Gives the deterministic key, the
  type, the fields, the agent-filed versus referenced distinction, and what to
  do when filing succeeded and recording failed. Does not authorise filing
  anything.
---
# GitHub accounting
Mechanics of the write (document, compare-and-swap, errors): skill `haystack`.
The project is the activity project that `haystack whoami` names. One record
per artifact, there and nowhere else: records of other projects link to it
(`["about","<activity project>:github-…"]`) and never copy it.
1. Account: `gh api --hostname github.com user`; keep `login` and `node_id`.
   Never infer authorship from git configuration.
2. Identity, on github.com only, with header `X-Github-Next-Global-ID: 1`:
   `gh api graphql --hostname github.com -H 'X-Github-Next-Global-ID: 1' -f query='query($owner:String!,$repo:String!,$number:Int!){repository(owner:$owner,name:$repo){issueOrPullRequest(number:$number){__typename ... on Issue{id number url issueState: state author{login}} ... on PullRequest{id number url prState: state author{login} headRefOid baseRefName}}}}' -f owner=<owner> -f repo=<repo> -F number=<n>`
   `Issue` is kind `issue`, `PullRequest` is kind `pr`; anything else: stop and
   report. The node ID is the returned `id`, exactly; the state is
   `issueState` or `prState`. Never send credentials to a host or redirect
   taken from a stored URL.
3. Key: `<activity project>:github-<kind>-<digest>` (percent-encode the
   project name if it has characters outside letters, digits and `-._~`),
   where the digest is printed by
   `python3 -c 'import hashlib,json,sys;print(hashlib.sha256(json.dumps(["github-artifact-v1","github.com",sys.argv[1],sys.argv[2]],separators=(",",":"),ensure_ascii=False).encode()).hexdigest())' <kind> <node id>`
   (64 hexadecimal characters, never shortened). Never derive a key from the
   URL: different spellings of one artifact must give one key.
4. Document: `type` is `github-issue` or `github-pr`, never `fact`;
   `status: actual`; `human-attention: required` on the first write;
   importance from the evidence. `fields.github`: `identity_format:
   "github-artifact-v1"`, `host`, `kind`, `node_id`, `repository`, `number`,
   `url` (the returned URL, after checking that it is HTTPS on github.com and
   the path of that issue or pull request; no tracking parameters or
   fragment), `state` and `state_observed_at`, `author_login`; a pull request
   adds `head_sha` and `base_ref`. Beside it: `relation`, `relation_evidence`,
   `account` (`login`, `node_id`), a sanitised `summary`. GitHub's open or
   closed state lives in `fields.github.state`, never in `status`.
5. `relation` is `agent-filed` only when the filing was observed in this
   session or retained evidence shows that an agent filed it; check that
   `author{login}` is the account of step 1 first: a matching account alone
   does not make it agent-filed. An existing issue you found instead of filing
   a duplicate, and any artifact you merely met, is `referenced`.
6. Existing key: `get` first. Stored kind or node ID different or missing: a
   collision; report it and write nothing. Keep edits a person made. Do not
   set attention back to `required` unless something materially new happened,
   and say what in `attention_reason`.
7. Filing succeeded and the identity lookup or the recording failed: report
   both outcomes separately, keep the sanitised URL and the pending document
   for a retry, and do not file again. Capture across a crash between the two
   services is not guaranteed.
Recording does not authorise filing: a pull request needs its own permission.

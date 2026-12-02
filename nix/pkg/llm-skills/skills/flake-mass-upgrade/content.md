# Flake mass upgrade audit

Manually-triggered skill. Run it from a **workspace**: a directory whose
immediate children are flake checkouts. It audits every member with the
`flake-upgrade` skill and merges the results into one report. An input that
several members share gets **one target revision for all of them**. **Do not
apply any change until the user reviews the report and explicitly asks.**

Read the `flake-upgrade` skill in full before you start (it is installed
beside this one: `../flake-upgrade/SKILL.md`). Its research rules (a)–(d),
its "Rows to print" rule, `verbose`, its Phase 4 and its guardrails hold for
every member. This skill adds only what a workspace needs.

## Step 1 — Members

The workspace is the working directory, unless the user names another one. If
it is itself a flake (`flake.nix` at its root), stop and say so: the user
wants its parent directory, or the `flake-upgrade` skill.

Run the helper from the appendix on the workspace. It reads `flake.lock` and
git metadata only and prints JSON:

- `members`: the immediate children that are git work trees with a
  `flake.nix` at their root, one per repository, with HEAD, branch, `dirty`,
  `published` (the upstream branch as last fetched; nothing is fetched now),
  `unpublished` (commits that branch lacks) and `behind_upstream` (commits
  HEAD lacks). Flakes further down (fixtures, debug copies) are not members.
- `skipped`: other children that have a `flake.nix`, with the reason. A
  second checkout of a member's repository is skipped; if the user wants that
  one instead, they say so.
- `order`: the members, providers first.
- `links`: inputs whose repository is another member (the provider), with the
  commits the lock is behind the provider's published branch
  (`behind_published`) and behind its HEAD (`behind`).
- `shared`: repositories that two or more members have as an input, with each
  member's ref, locked revision and date. `follows` marks an alias (a
  root-level `follows`), `fixed` a revision written into `flake.nix`.
- `single`: all other inputs.

## Step 2 — Research

- **Shared inputs.** For each `shared` repository and ref resolve the tip
  **once** for the whole workspace and use that revision for every member:
  `git ls-remote <repository-url> <ref>` (`HEAD` when no ref is declared).
  Never let two members resolve the tip separately: the branch moves between
  two calls.
  - A `fixed` row stays where it is. It is not part of the alignment; a newer
    release is a finding for that member's Table C.
  - An alias has the revision of the lock it follows. If that lock is a
    member's, it aligns when that member's change is propagated; if not, it
    cannot be aligned without a change of `flake.nix`.
  - Members that track different refs of one repository have different
    targets. Do not merge them; report it under "Needs decision".
- **Links.** A consumer can lock only what the provider has published at the
  URL the consumer declares. Resolve that tip once per provider
  (`git ls-remote`, as for a shared input): it is the target for every
  consumer of that provider. `behind_published` counts up to it when it is
  the helper's `published`; if the remote has moved since the last fetch, say
  that the count is older than the remote. The provider's unpublished
  commits, and what this round changes in it, reach no consumer before they
  are published (Step 4).
- **Each member.** Run Phases 1 and 2 of `flake-upgrade` in the member's
  directory, under that member's own instructions (`AGENTS.md`, header
  recipes, update scripts). Leave the shared inputs and the links out of its
  Table C: they are reported once, in Tables S and W. Members are independent:
  when the harness can delegate, give each member to a worker that can run
  commands, with `flake-upgrade`, the member's directory, the inputs to leave
  out and the order to change nothing; otherwise audit them one after another
  in `order`.

## Step 3 — Report

One report for the workspace. Start with the date, the workspace path and one
line per member in `order`: name, short HEAD, branch and, where they apply,
`dirty`, `N unpublished`, `N behind upstream`. Then the skipped directories.

### Table S — Shared inputs

| Input | Ref | Locked now | Target (rev, date) | Moves | Notes |
|-------|-----|------------|--------------------|-------|-------|
| … | `github:…/<ref>` | per member | one for all | members | risk |

One row per repository and ref. `Locked now` names every member that has the
input with its short revision and date, an alias as `= <member>/<input>`.
`Moves` lists the members whose own lock changes, then the aliases that come
with them. A `fixed` pin of the same repository goes into Notes.

### Table W — Workspace links

| Provider | Consumer | Locked (rev, date) | Target (rev, date) | Behind | Unpublished | Notes |
|----------|----------|--------------------|--------------------|--------|-------------|-------|
| … | … | `abc1234`, 2026-… | published tip | commits | of the provider | |

`Behind` counts from the lock to the target. `Unpublished` are commits of the
provider that no consumer can lock yet.

### Tables A, B, C — every member

The three tables of `flake-upgrade` with a leading `Flake` column, rows in
`order`. Table C holds only the inputs that are in neither Table S nor
Table W.

### Rows to print

For Tables A, B and C the rule of `flake-upgrade` decides, member by member.
`verbose` prints every row of all five tables. By default:

- Table S — print a row when a member would move, or when the members are on
  different revisions now.
- Table W — print a row when the lock is behind the target, or when two
  consumers lock different revisions of one provider.

Below each table account for the rows left out in one line, as `flake-upgrade`
does: for A, B and C member by member; for S name the inputs that are aligned
at the tip; for W the links that are current.

### Summary block (required)

1. **Order of work** — one numbered line per member, providers first: the
   shared inputs and links it pins and their targets, its actionable rows,
   and what waits for a provider to be published.
2. **Needs decision** — as in `flake-upgrade`, and: different refs of one
   repository, publication.
3. **No action** — one line: how many entries are unchanged, and that
   `verbose` lists them.
4. **Explicit stop** — one line:

   > No changes applied. Tell me what to execute: rows by flake and name,
   > "all shared inputs", "all links", or "do all actionable". Nothing is
   > pushed without your word.

## Step 4 — Apply (only on explicit request)

Inside a member follow Phase 4 of `flake-upgrade`: plan, the repository's own
worktree and validation rules, scoped git operations. The pins of shared
inputs and links are one round over all members (1 and 2); each member's own
rows follow, providers first (3).

1. **Pin: the target of the report, the same in every member.** In each
   member that has the input as its own, under that member's name for it:

   ```bash
   nix flake lock --override-input nixpkgs github:NixOS/nixpkgs/<target-rev>
   ```

   For a `git+…` input use the declared URL with `rev=<target-rev>` added.
   This rewrites `flake.lock` only; `flake.nix` keeps tracking the ref. Do not
   run `nix flake update <input>` member by member: two runs can resolve two
   tips. A link is pinned the same way, to the provider's published tip of
   the report, in every consumer of that provider. If the report is more than
   a day old, or the user asks for the latest, resolve the tip again once and
   state the new target first.
2. **Validate every member, then commit.** Commit nothing until each member
   that took a pin has passed what its repository requires. A check that
   fails the same way on the old lock is not the pin's doing: name it in the
   report; it does not block. When a member cannot take a pin (the pin
   breaks it, or it is dirty), no member takes that input: pin it back to
   its old revision wherever you moved it, say what stood in the way, and
   ask. A round never leaves the members' own pins of one input on two
   revisions. Then commit `flake.lock` in each member, providers first.
3. Apply a member's own rows (Tables A, B, C), validate as that repository
   requires, and commit them before you go on to its consumers.
4. **Unpublished work moves by propagation only.** What a provider has not
   pushed, this round's commits included, reaches its consumers, and the
   aliases that follow their locks, only after publication. After the local
   commits stop and report which locks wait for it. Pushing needs the user's
   explicit word. With it, use the `flurry` skill for the cascade when
   `flurry` is installed (`flurry plan`, then `flurry sync`). Without flurry
   go member by member in `order`: push, then pin the provider's input in
   each consumer to the pushed revision, validate, commit.
5. To check a consumer against an unpublished provider, override for one
   command and never write it into a lock:

   ```bash
   nix flake check --no-write-lock-file \
     --override-input <input> path:../<provider>
   ```
6. **Verify.** Run the helper again and report, for every shared input, each
   member's revision: aligned, or which members wait for propagation.

## Guardrails

- **The report phase is read-only in every member**: no lock update, no
  `git fetch`, no worktree, no commit. Remote tips come from `git ls-remote`.
  Set `GIT_OPTIONAL_LOCKS=0` for git there, so that `git status` does not
  take the index lock of a checkout someone else is working in.
- **One target per shared input.** Two members never end on different
  revisions of one ref, whether because they were updated at different
  moments or because one of them could not take the pin.
- **Never align by editing `flake.nix`** (another ref, a new `follows`) unless
  the user chose that row.
- **A dirty member is audited, not changed**, until the user says how to treat
  its edits.
- **No push, no deployment, no activation** (`home-manager switch`,
  `nixos-rebuild`) without the user's explicit word.
- **Stay inside the workspace.**

## Appendix: helper script

Take the script from this file as it stands; do not retype it from memory:

```bash
awk '/^```python$/{f=1;next} /^```$/{f=0} f' <this SKILL.md> > /tmp/lockmatrix.py
python3 /tmp/lockmatrix.py <workspace>
```

It needs only the Python standard library and `git`; checked with Python 3.14
on lock files of version 7.

```python
#!/usr/bin/env python3
"""Lock matrix of a flake workspace: reads flake.lock and git metadata only.
usage: lockmatrix.py [WORKSPACE]   (JSON on stdout; no network, no writes)"""
import collections, datetime, json, os, re, subprocess, sys

QUIET = {**os.environ, "GIT_OPTIONAL_LOCKS": "0"}             # never refresh a member's index

def git(d, *args):
    r = subprocess.run(["git", "-C", d, *args], capture_output=True, text=True, env=QUIET)
    return r.stdout.strip() if r.returncode == 0 else None

def key(url):
    """host/path of a repository URL: the same for a remote and a lock entry."""
    scheme = re.match(r"^(git\+)?[a-z+]+://", url)
    u = re.sub(r"^[^@/]+@", "", url[scheme.end():] if scheme else url)
    if scheme:
        u = re.sub(r"^([^/:]+):\d+/", r"\1/", u)             # drop a port
    elif re.match(r"^[^/:]+:", u):
        u = u.replace(":", "/", 1)                            # scp form host:path
    return re.sub(r"(\.git)?/*$", "", u).lower()

def repo(node):
    l, o = node.get("locked", {}), node.get("original", {})
    hosts = {"github": "github.com", "gitlab": "gitlab.com", "sourcehut": "git.sr.ht"}
    if "owner" in l:
        host = l.get("host") or hosts.get(l["type"], l["type"])
        k = f"{host}/{l['owner']}/{l['repo']}".lower()
    elif l.get("type") == "path":
        k = os.path.realpath(l["path"])
    else:
        k = key(l.get("url") or o.get("url") or o.get("id") or "?")
    return k + (f"?dir={l['dir']}" if l.get("dir") else "")

def day(t):
    return datetime.datetime.fromtimestamp(t, datetime.timezone.utc).strftime("%Y-%m-%d") if t else None

ws = os.path.realpath(sys.argv[1] if len(sys.argv) > 1 else ".")
members, skipped, taken = [], [], {}
found = [e for e in sorted(os.listdir(ws)) if os.path.isfile(os.path.join(ws, e, "flake.nix"))]
for e in sorted(found, key=lambda e: os.path.isfile(os.path.join(ws, e, ".git"))):    # main work trees first
    d = os.path.realpath(os.path.join(ws, e))
    if git(d, "rev-parse", "--show-toplevel") != d:
        skipped.append({"dir": e, "reason": "not a git work tree"})
        continue
    origin = git(d, "remote", "get-url", "origin")
    ident = key(origin) if origin else d
    store = os.path.realpath(os.path.join(d, git(d, "rev-parse", "--git-common-dir")))
    other = taken.get(store) or taken.get(ident)
    if other:
        skipped.append({"dir": e, "reason": f"another checkout of the repository of {other}"})
        continue
    taken[store] = taken[ident] = e
    ahead, lacks = git(d, "rev-list", "--count", "@{u}..HEAD"), git(d, "rev-list", "--count", "HEAD..@{u}")
    members.append({"member": e, "path": d, "head": git(d, "rev-parse", "HEAD"),
                    "branch": git(d, "branch", "--show-current"),
                    "dirty": bool(git(d, "status", "--porcelain")), "origin": origin, "repo": ident,
                    "published": git(d, "rev-parse", "@{u}"),   # upstream branch as last fetched
                    "unpublished": int(ahead) if ahead is not None else None,
                    "behind_upstream": int(lacks) if lacks is not None else None})

rows = []
for m in members:
    path = os.path.join(m["path"], "flake.lock")
    lock = json.load(open(path)) if os.path.isfile(path) else {"root": "root", "nodes": {"root": {}}}
    nodes = lock["nodes"]
    def resolve(target):                                      # a node name, or a follows path
        if not isinstance(target, list):
            return target
        cur = lock["root"]
        for name in target:
            cur = resolve(nodes[cur]["inputs"][name])
        return cur
    for name, target in sorted(nodes[lock["root"]].get("inputs", {}).items()):
        n = nodes[resolve(target)]
        l, o = n.get("locked", {}), n.get("original", {})
        ref = f"registry:{o['id']}" if o.get("type") == "indirect" else o.get("ref")
        rows.append({"member": m["member"], "input": name, "repo": repo(n), "ref": ref,
                     "fixed": "rev" in o, "follows": "/".join(target) if isinstance(target, list) else None,
                     "rev": l.get("rev"), "date": day(l.get("lastModified")), "flake": n.get("flake", True)})

by_repo = {m["repo"]: m for m in members}
links, shared, single, groups = [], [], [], collections.defaultdict(list)
for r in rows:
    p = by_repo.get(r["repo"])
    if p and p["member"] != r["member"]:
        def behind(tip):                                      # None: the lock is not in that history
            known = r["rev"] and tip and git(p["path"], "merge-base", "--is-ancestor", r["rev"], tip) is not None
            return int(git(p["path"], "rev-list", "--count", f"{r['rev']}..{tip}")) if known else None
        links.append({**r, "provider": p["member"], "provider_head": p["head"], "behind": behind("HEAD"),
                      "provider_published": p["published"], "behind_published": behind(p["published"])})
    else:
        groups[r["repo"]].append(r)
for k, g in sorted(groups.items()):
    if len({r["member"] for r in g}) < 2:
        single += g
        continue
    free = [r for r in g if not r["follows"] and not r["fixed"]]
    shared.append({"repo": k, "refs": sorted({r["ref"] or "HEAD" for r in free}),
                   "aligned": len({r["rev"] for r in free}) <= 1, "rows": g})

order, left = [], {m["member"] for m in members}
while left:                                                   # providers first
    ready = sorted(m for m in left
                   if not any(l["member"] == m and l["provider"] in left for l in links))
    if not ready:
        order.append(f"CYCLE: {sorted(left)}")
        break
    order += ready
    left -= set(ready)
json.dump({"workspace": ws, "members": members, "skipped": skipped, "order": order,
           "links": links, "shared": shared, "single": single}, sys.stdout, indent=1)
```

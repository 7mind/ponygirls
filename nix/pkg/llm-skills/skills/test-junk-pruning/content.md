# Pruning junk from a test suite

An assertion is junk when its verdict does not depend on a rule of the
product. Either it cannot fail; or it restates a declared value (a sentence,
a default, a version, a hash, a list that the code states), so that it fails
only when that value is edited on purpose, and is then edited to match; or
its subject is not the product. The full criterion is in the section "Before
the Axes" of the skill `constructive-test-taxonomy`.

The field rules come from one cleanup of the tests of three repositories
(below: the source cleanup). Marks say how little a rule rests on: [one
cleanup, three repositories], [one owner's decision], [hypothesis]. An
unmarked rule is not thereby proven. Nothing here grants authority.

## 1. The decision, per assertion

1. **Name the mistake** in the product that would make the assertion fail,
   and that the diff of the mistake would not show: a broken rule (a
   condition, a derivation, the route of a value to its use, a parser, an
   effect), two places that stopped agreeing, a dependency that changed.
2. **Subtract** every value copied from the code under test: sentences,
   defaults, versions, hashes, lengths, lists, whole outputs.
3. **Look at what remains.** Nothing that can fail: **remove**. A rule,
   observed through a copied value: **repair**; where the copy cannot be
   replaced without changing production code outside your task (no name is
   exported, a refusal is known only by its message, a limit only by its
   number): **keep and list** it. A rule, an agreement or a dependency,
   tested without a copy: **keep**. A class that is the owner's to decide
   (section 4): **ask the owner**.

Repair is preferred to removal wherever a rule is under test: the copy was
the fault, and a removal loses the test of the rule. Keep the test and
replace the copy:

- by a reference to the definition (Nix; `on` and `off` are two renderings):
  ```nix
  # before: assert !(lib.hasInfix "Commit only when asked" off.text);
  assert lib.hasInfix sections.commit.heading on.text;
  assert !(lib.hasInfix sections.commit.heading off.text);
  ```
- by the test's own input, as awkward as a real one (Python):
  ```python
  # before: assert "File issues only when asked" in compose(token()).prompt
  prompt = compose(token(policy="POLICY <7f3a> & more")).prompt
  assert "POLICY <7f3a> & more" in prompt
  ```
- by a contrast of two cases that must differ (TypeScript). A contrast
  keeps what the copy knew about which case has what:
  ```ts
  // before: assert.equal(describe({ hybrid: true }), COPY_OF_DESCRIPTION);
  assert.equal(describe({ hybrid: true }), texts.hybrid);
  assert.equal(describe({ hybrid: false }), texts.basic);
  assert.notEqual(texts.hybrid, texts.basic);
  ```
  A bare `notEqual` of the two cases passes when they are swapped: use it
  only where the difference alone is required.

- A reference serves a value that passes through the rule. The expected
  result of the rule itself comes from the requirement, worked out by hand or
  by another route; taken from the code under test, it makes a test that
  cannot fail.
- A named constant may itself be a copy kept among the test's fixtures: read
  where it is defined.
- The list of what was kept with its copy names, per entry, the export that
  would allow the repair.
- Control after a repair: break the rule the test is for (select the wrong
  branch, drop the condition) and the test fails; reword the text and it
  passes. When unsure, keep the test and list it as "left, unsure".

## 2. Before any edit

1. Run everything at the base and record what is red, and the number of
   tests per suite. A check that is red before you start is a finding, and
   later failures must not be laid on the pruning. [one cleanup, three
   repositories: of five red checks, three were restatements that a
   deliberate change had overtaken, and two had caught real defects]
2. Note what runs each test: a pipeline, an aggregate target, nothing. A test
   that no pipeline runs is a finding of its own. So are a pipeline that
   compiles or evaluates and never runs, and a test always skipped there.
3. Write down the classes you will apply, and present them as your reading,
   open to the owner's correction.
4. Search large suites for the classes; do not read them test by test. Words
   that found cases: `description`, `prompt`, `guidelines`, `README`,
   `match`, `includes`, `hasInfix`, `readFile`, `sha256`, `receipt`.

## 3. The classes

### 3.1 Restatements

**Wording.** Text written for a model or a person (agent instructions,
prompts, skills, tool and command descriptions, notices, help, READMEs),
matched by substring, regular expression, literal sentence, length or hash.

- Remove such a match. Remove also an assertion that an old wording is
  absent, when no source holds it any more. An assertion that particular
  data is absent from an output (a secret, a token, another user's text)
  tests a rule: keep.
- Keep, and repair where it holds a copy, a test of a mechanism that handles
  text: a placeholder is substituted; a toggle removes the section it owns; a
  message carries dynamic values (ids, counts, paths); a part appears
  depending on state.
- Keep a format that a program parses, and a limit that a consumer or a
  written convention sets (the maximal length of a command description): any
  wording within the limit passes. The keys, flags and values that a
  consumer outside the code under test requires (a model, a client, a stored
  file) are such a format, not a mirror; a list that the consumer merely
  shows or enumerates is not.
- Keep a comparison of whole messages that tells one refusal from another:
  a rule is under test. Locate by a name where one exists; list the rest.
- Before deleting a whole wording test, look inside for facts that are not
  wording: a dynamic value, a number cross-checked with a constant, the only
  run of an option. Where a help-text match was the only run of `--help`,
  keep the run and assert its exit status.

**Mirrors and pins.** The test repeats a default, version, hash, name or list
that the code states, with no condition, derivation or merge between the
setting and the asserted value.

- Remove a test that consists of mirrors. A mirror line inside a test of
  behaviour goes alone and the test stays; where the edit costs more than
  the line (section 5, a file another session is editing), list it instead.
- Keep a pin that a rule of the repository orders, for example a test of
  the production default of a timing that other tests shorten.
- Keep an expected value computed independently of the code, and a value with
  an outside authority (a wire format, a standard's test vector).
- Keep an agreement between two definitions that are edited separately: a
  granted tool name and the registered one; a timeout in a deployment file
  and the deploying program's constant; a number in a description and the
  limit it describes.
- Keep invariants across accounts, hosts or profiles, with the negative
  controls that keep a parity test from passing on nothing.
- Keep a premise test of third-party behaviour, and a check of drift from an
  upstream implementation whose rules the code repeats.

**Golden files of whole outputs.** A golden file that stands for a property
("switching X off adds only flag F") is repaired by contrast: compare two
renderings of one run and delete the file. The baseline of a finished
migration goes; keep as direct assertions what its driver checked besides.
The baseline of a migration still under way stays until it ends.

### 3.2 Text of sources and generated artifacts, matched instead of run

- Remove a match only when the text is static, or when you can name the check
  that runs the artifact and observes the same effect. No name, no removal.
  The named check must run in a pipeline and pass: a red one covers nothing.
- Keep a match that is the only test of a conditional (arguments a setup
  script gets by option state; lines present for one kind of server only), of
  a derived value (a directory computed per platform), of an agreement
  between two definitions, or of a property that running cannot show (the
  shared sources name no add-on implementation).
- A test that cuts code out of a source by text and executes it runs the
  code: the cutting is no ground for removal. Judge its assertions by
  section 1.

A rule about form ("text matched instead of run") removed nine real tests in
the source cleanup, and all nine had to be restored.

### 3.3 Receipts, result flags, tests of test tooling

- A receipt is a file written to a check's output only to be archived. Show
  that no process reads it by a search of every repository that consumes the
  check's outputs. A search finds neither a person who reads it nor a
  consumer set up outside the repositories: where either may exist, ask the
  owner or leave it [hypothesis]. Remove it with the bookkeeping
  that only fills it: lists of passed names, pinned counts, source hashes.
  Readers were found twice: a script read a counts file, and another check
  matched a log marker.
- A result flag that nothing reads: end the test with plain success.
- Remove tests whose only subject is the suite's own scaffolding: its
  driver, a fixture's catalogue, a helper. Where the tooling is what the
  project ships, it is the product. A controller that stored a case's
  exception as text for a receipt becomes a loop that raises at once with the
  case's name.
- Keep fixture safety interlocks (a fixture refuses a database or process it
  does not own): the mistake has an effect outside the test. Keep contract
  suites run against a real adapter and an in-memory double (`dual-tests`),
  a guard that keeps test classes from being skipped, and an assertion on a
  test's own fixture that keeps a loop or a comparison from passing on
  nothing.

### 3.4 Obsolete guards, assertions that cannot fail, files no check runs

- A guard of a name: search the repository and its dependencies for a
  producer, and rule out input from outside that may still carry the name
  (stored data, a supported older client); none, remove. An assertion that
  something stays disabled, closed or absent which a mistake elsewhere could
  enable is an invariant, not such a guard: keep. A guard of a migration: the
  issue is closed and the configuration is in the new state; move its
  assertions of logic first.
- A case named after something retired may be the only case of a live
  branch: keep it and rename it.
- Cannot fail: the existence of a file that the install step just copied; a
  default compared with itself; an expectation computed by the same call
  with the same inputs as the result (two calls that differ in one input are
  a contrast); a copy of a documented example that nothing compares with it.
  Where the subject is real and only the form cannot fail, repair it: the
  expectation comes from the requirement. [hypothesis]
- Repeats: a case that a later helper re-runs more strictly (remove the
  weaker only when the command line is the same); substrings that an equality
  already implies; a check that builds the same thing as another and
  forces no assertion of its own.
- A test file no check runs: the evidence is the check's command line and a
  search for importers. Delete what is superseded; leave manual tools that a
  README names; report both.

## 4. What is the owner's to decide

Read why the assertion exists; then ask once per class, with options and a
recommendation. Land the rest meanwhile, and prepare the class as commits of
its own. The classes, and what one owner decided for two of them, which is
not a default [one owner's decision]:

- A pin that a comment documents as a deliberate stop. Not decided in the
  source cleanup. Where it goes, the comment is false: correct it or report
  it.
- Assertions that repeat a real host's or deployment's configuration:
  removed. Tests of module logic, invariants across accounts and hosts, and
  the evaluation of every configuration stayed.
- Length or hash pins of a text measured in a behaviour trial: removed, in a
  commit of their own. The trial's README records length and hash.

## 5. What a removal costs outside the test

- Test files inside a package's source, and test lines inside a package's
  build, are part of the package. Changing them changes the package and
  everything that embeds it; a test file in a directory that many checks copy
  changes all of them. Before landing, compare what would be deployed at the
  base and at the head, and tell the owner what changes.
- [one cleanup, three repositories] The tests of a command-line tool were
  part of its source. Removing 35 junk lines changed the tool, a wrapper, a
  generated configuration file, a provisioning script, and so the unit file
  of a long-running user service, which an activation may then restart. The
  comparison came after the merge, when one host had activated the change.
  The edit was reverted and waits for the next real change of the package.
- A merge into the main branch may be a publication: another process may
  push it within minutes. Compare before the merge.
- Leave a trivial install check of a deployed package: no rebuild for it.
- Text that names what you remove (READMEs, aggregate targets, comments,
  another repository's list of checks) is corrected in the same commit.

## 6. Verification

1. Count the tests per suite again: a class explains every difference.
2. Run exactly what changed, at a committed head, and what the repository's
   own rule asks. The verdict is the exit status, never lines of a log.
3. After trimming a test, show that it can still fail: flip one kept
   expectation, see the failure, restore, and see an empty diff.
4. A changed check that fails: run it at the base and report both. A check
   that this host cannot run is reported as not run, with the reason.
5. Never weaken an assertion of behaviour to make a check pass. Report
   production code that is left without a test.

## 7. Organising a large pruning

- Briefs, owned paths and landing: see `subagent-campaign`.
- Read-only reviewers per slice get the classes and cite path and line, or
  say "not read". Check their reports: find tests by title, settle "inferred
  to fail" by a run at the base, carry every caveat into the writer's brief.
- Every item of class 3.2 in a writer's brief names its counterpart check or
  says "keep unless you find one". The nine wrong removals were items of the
  coordinator's briefs, not choices of the writers.
- Writers get owned paths. The coordinator keeps the file that registers
  checks, and reads every diff before taking it.
- One commit per class. A removal that reverses another session's deliberate
  decision is a commit of its own; so is each restoration.

## 8. The report

Per repository: checks and tests before and after; removed, by class;
repaired; restored, and why; kept although it looked like junk; left, unsure;
red at the base; not run, and why; what the next deployment replaces because
of the change; decisions open with the owner; found and not fixed.

## Boundaries

- Not for making a failing check pass, for adding tests, for flaky or slow
  suites, or for refactoring a harness. Not for a suite whose product is the
  text: messages a client matches, output a script parses, wording that a
  rule prescribes.
- Grants no merge, push, deploy or owner-decision authority.
- The field rules rest on one cleanup of about 210 checks in three related
  repositories of one owner: Nix checks with TypeScript, Python and shell
  suites behind them. No rule was tried a second time.
- Repair as the default, and the removal of single mirror lines inside
  tests of behaviour, are newer than that cleanup, which left most of both
  as they were and listed them. [hypothesis]

## Appendix: Nix flakes

1. Baseline before the first edit, and the same map into a file of its own
   after each merge; the baseline stays. `null`: the check fails evaluation.
   Any other error aborts the command.
   ```
   nix eval --json .#checks.x86_64-linux --apply 'cs: builtins.mapAttrs
     (_: c: let r = builtins.tryEval c.drvPath; in
       if r.success then r.value else null) cs' > base.json
   ```
2. Compare two maps, then build exactly the changed and the added checks
   (`nix build <attrs> --no-link --keep-going`). Per check the verdict is
   that its `out` output is valid afterwards (`nix path-info "<drv>^out"`).
   ```
   jq -n --slurpfile a base.json --slurpfile b new.json '$a[0] as $A | $b[0]
     | { removed: (($A | keys) - keys), failing: [keys[] as $k
           | select(.[$k] == null) | $k], changed_or_added: [keys[] as $k
           | select(.[$k] != null and .[$k] != $A[$k]) | $k] }'
   ```
3. An unchanged path says that your change did not alter that build, not
   that the check passes. It says nothing about assertions that Nix
   evaluates: a check whose builder is `touch $out` kept one path while a
   commit removed many of its assertions. For such a check the evaluation of
   step 1 is the run. To show that it can still fail, flip an expectation and
   see `nix eval .#checks.<system>.<check>.drvPath` fail.
4. An aggregate that forces many test files at once stops at the first
   failure. Evaluate each member alone under `tryEval`, imported from
   `flake.outPath`: imported from the working tree, modules that a fixture
   names by path are declared twice.
5. A walk of two derivation graphs finds why two derivations differ. New
   files need `git add -N`: a flake build does not see untracked files.
6. What a Home Manager flake would deploy (section 5), with `$ref` once
   `git+file://<repo>?rev=<base>` and once the head: per profile the
   activation package and every user unit file. A unit whose path differs
   gets a new file at the next activation; whether the running service is
   restarted then is the activation's and the unit's matter: report both.
   ```
   nix eval --json "$ref#homeConfigurations" --apply 'hs: builtins.mapAttrs
     (_: h: let files = h.config.xdg.configFile; in {
       activation = h.activationPackage.drvPath;
       units = builtins.listToAttrs (map (n: { name = n; value =
         builtins.unsafeDiscardStringContext (toString files.${n}.source); })
         (builtins.filter (n: builtins.substring 0 13 n == "systemd/user/")
           (builtins.attrNames files))); }) hs'
   ```

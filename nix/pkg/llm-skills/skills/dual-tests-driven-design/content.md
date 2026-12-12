# Dual-tests-driven design

A way to shape an application so that its logic is written and tested before
any external system is touched, every integration stays replaceable, and the
application can run with nothing installed. Use it by default for
applications and services in any language: programs that have logic of
their own and integration points. A one-off script and a pure library need
none of it; a small tool needs it only where an integration point would
otherwise make its tests slow or impossible.

The dual tests are the forcing function; the result is a design. The test
pattern itself is in `dual-tests`, the grading of tests in
`constructive-test-taxonomy`, the Scala implementation of all of it in
`izumi`.

## Terms

- **Component**: an interface and one or more implementations. Callers hold
  the interface.
- **Business logic**: the components that decide: validation, rules,
  orchestration. Usually one implementation each.
- **Integration point**: a component through which the application reaches
  what is outside its process: a database, a queue, a file system, a
  transport, another service of ours, a third-party API; also the clock and
  randomness where logic depends on them. *External* when the other side
  cannot be changed by us (PostgreSQL, a payment provider); *evil* when it
  cannot even be run in isolation (billed per call, internet only, no test
  mode).
- **Dummy**: a hand-written in-memory implementation of an integration
  point. Not an automatic mock: it implements the interface honestly and
  knows nothing about its callers.
- **Scene**: the external systems a run needs. *Managed*: the run starts
  them itself (containers). *Provided*: they are expected to exist.
- **Integration check**: a predicate saying whether an external system is
  reachable. A failed check stops an application at start and skips a test;
  it does not fail the test.
- **Role**: an entrypoint of the application, a service or a one-shot task.
  One binary holds many roles; a launch names the ones to start.
- **Micro-monolith**: an application whose services are roles of one
  launcher. The same build runs as one process, as a few, or as one per
  role.
- **Product simulation** (the "perfect simulation"): all roles in one
  process, every integration point on its dummy.

## The rules

1. **Every component has an interface.** Its consumers are written against
   the interface and get an implementation from the wiring, never by
   constructing or importing one.
2. **Business logic depends on interfaces only** and does no I/O of its
   own. All decisions, validations and computations live here.
3. **An integration point is narrow and dumb.** One interface per external
   concern, shaped by what the logic needs and not by what the vendor
   offers. Its implementations translate, call and translate back; they
   decide nothing.
4. **An integration point has, as a rule, at least two implementations**:
   a dummy and a real one. Business logic usually has one.
5. **Dummies are product code.** They live in the main sources beside the
   real implementations, not in the test tree: the application itself can
   be started on them, and other modules' tests reuse them.
6. **One place wires.** Dependencies arrive through constructors; no
   globals, no singletons, no service locator. Which implementation a run
   uses is chosen at start by configuration, never by editing code and
   never by an `if (test)` inside a component.
7. **Interfaces declare the outcomes the caller must handle** as values:
   domain errors, not the exceptions of one implementation. What only one
   implementation can suffer (a lost connection) is wrapped into a
   declared outcome when the logic reacts to it, and is a defect otherwise.
8. **Tests go through interfaces** wherever that is possible, are written
   once as abstract suites, and run in two environments: all dummies, and
   all real implementations.

## The order of work

1. **Model and interface of the logic.** Inputs, outputs and expected
   errors as closed data types; then the interface of the business-logic
   unit. Start with no error where none is known yet; add them as they are
   discovered.
2. **Implement the logic.** Each time it needs the outside world, stop and
   write the interface it needs, then a dummy of it, and continue. No
   schema, no client library, no container yet.
3. **When logic and dummies have a rough shape, write the abstract tests**:
   suites for the logic through its interface, and a contract suite for
   every integration-point interface. Run them on the dummies and iterate.
   This loop takes seconds: use it to get the behaviour right.
4. **Run the application on dummies** (a role, a flag) as soon as there is
   an entrypoint. Whoever needs the product (a front end, a demo, another
   team) can use it from this point.
5. **Write the real implementations**, one integration point at a time.
   Run its contract suite on it, then the logic suites with everything
   real. Failures are expected here and finding their cause is the purpose
   of the step. The real implementation is wrong: fix it. The suite pins
   something only the dummy does, or misses something only the real system
   does: correct the suite. The dummy differs where it matters: fix the
   dummy. The interface leaks: change the interface. Never fork the suite
   by implementation and never delete the failing leg.
6. **Make the real leg unattended**: an integration check for each external
   system, and a managed scene (containers started by the test run) where
   one is possible.
7. **Add the few tests that need exact semantics** of the real system
   (isolation levels, lock contention, vendor error codes) as a small suite
   that runs on the real implementation only.
8. **Check the wiring for every supported configuration** without starting
   anything: at compile time where the tooling can, otherwise by a test
   that builds the object graph for each combination.

Steps 2 and 3 alternate freely. What must not happen is step 5 before 3:
logic first written against a real database acquires its accidents, and the
dummy written afterwards only imitates them.

## A good dummy

- **Honest.** It keeps the promises of the interface that the logic relies
  on: uniqueness, ordering, not-found, conflicts, read-your-writes. Refuse
  what the real system refuses.
- **Cheap.** It does not model what the logic does not depend on: no
  connection failures in the dummy of a database. It does model what is
  the substance of the domain: the dummy of a UDP transport can lose and
  reorder packets.
- **Plain.** In-memory data structures and simple concurrency primitives;
  safe under concurrent use, because tests run in parallel and the
  simulation serves real requests.
- **Self-contained.** Its state belongs to the instance and is created by
  the wiring; no static state. A test sets state through the interface.
- **Possibly controllable.** A dummy may offer controls the real thing
  cannot: advance the clock, drop the next message, say what the remote
  side will answer, show what was sent. A test that uses them runs on the
  dummy only and says so.
- **A sink still has a contract.** For a write-only integration point (a
  notifier, an audit log) the contract suite checks its declared outcomes;
  what was sent is read through a control of the dummy.
- **Never the real thing in disguise.** Do not bring a broker or a database
  engine into the process and call it a dummy; heavy dependencies run
  outside (containers) and belong to the real leg.
- **Not an automatic mock.** Mock frameworks assert calls, break
  encapsulation and do not survive refactoring; `dual-tests` names the one
  narrow use that is left for them.

For an evil integration point the dummy is the only leg that runs
unattended. Keep the real leg in a quarantined suite that is run on demand.

## Choosing implementations

- Name the dimensions in which runs differ, each with a closed list of
  choices, for example `repo: prod | dummy` (stores), `world: real | mock`
  (third parties), `scene: managed | provided` (who provisions), and the
  application's own, such as `transport: http | inprocess`.
- A binding of an implementation says under which choices it applies. A
  launch gives the choices: `app -u repo:dummy :orders`. Defaults are the
  production choices; tests state theirs.
- With a dependency-injection framework that has such axes this is
  declarative. Without one it is one function that takes the configuration
  and returns the wired application, with one branch per integration point
  in that function and nowhere else.
- Refuse an unsupported combination at start, not at first use.

## Tests

The mechanics (dummies against mocks, leaks, skipping) are in `dual-tests`.
What the design fixes:

- **Two environments, not a product.** Every suite runs all-dummy and
  all-real. Mixed combinations are not tested unless one is deployed.
- **The contract suite keeps the dummy honest.** A contract test that
  passes on the dummy and fails on the real implementation means that one
  of the two breaks the contract: find which, and fix it. A logic suite
  that passes on dummies and fails on real implementations, while both
  pass their contract suites, means that the contract is incomplete: add
  the clause, then fix whichever side breaks it.
- **The real leg is skipped explicitly** when its integration check fails,
  and the run that must exercise it (CI) verifies that nothing was skipped.
  A skipped leg usually still exits with success.
- **Tests own their data.** Suites share expensive resources and run in
  parallel: each test creates what it needs under fresh identifiers and
  asserts nothing about the whole store.
- **The dummy leg is the inner loop**; the real leg runs before a change is
  called done, and always in CI.

## Bonus: roles, the micro-monolith and the product simulation

This part needs a role launcher: distage, one of its ports (table below),
or a launcher the project already has. Where there is one, use it. Where
there is none, propose it; do not build a launcher framework unasked.
Services written in different languages do not share a process.

Give the application one launcher and make every entrypoint a role: each
service that would otherwise be a separate program, and each maintenance
task. The launch line names the roles and the choices:

```
app :orders                                    # one service, production wiring
app :orders :billing :notifier                 # several services in one process
app -u repo:dummy -u world:mock :all-roles     # the product simulation
app -u repo:dummy :import -- file.csv          # a one-shot task
```

- Only what the named roles need is constructed. Components that several
  roles need exist once.
- **Calls between roles go through an interface** with two transports: a
  direct call for roles in the same process, and the network one. The
  in-process transport is the dummy of that integration point; its
  contract suite runs on both.
- The same build is deployed as one process, as a few, or as one per role.
  Density and topology become a launch-time decision.
- **The simulation** needs nothing but the runtime: no database, no broker,
  no credentials. It gives every developer and every client team an
  isolated environment in one command, makes whole-product tests cheap,
  and shows integration defects between roles before deployment.
- It is a model. It does not replace a real environment; it replaces most
  of the reasons to wait for one. How faithful it is can be raised one
  dummy at a time.

A team that keeps roles in separate repositories can still build one
launcher from them; what the roles must share is the wiring framework.

## Tooling by language

| Language | Wiring with axes and roles |
|---|---|
| Scala | distage with distage-framework and distage-testkit: skill `izumi` |
| Go | `github.com/7mind/gore` |
| Python | `chibi-izumi` (`izumi.distage`, repository 7mind/izumi-chibi-py) |
| TypeScript | `@izumi-framework/izumi-chibi-ts` |
| C++ | 7mind/dicxx |
| C#, Unity | DICS (NuGet `DICS`, repository PlayQ/dics): axes, no role launcher documented |
| anything else | by hand, as below |

These are ports of distage: modules of bindings, axes and activations,
lifecycles and, DICS apart, verification that every activation gives a
plan and a role launcher with `-u axis:choice :role`. The ports are
young: each README gives the language version it needs (those of gore and
chibi-izumi also their status), and none documents the integration
checks, the configuration binding or the testkit of the Scala original,
so those parts are done as in *By hand*. Read the README of the one in
use before writing against it. In a new project a port is a choice to
state together with its status, so that the owner can strike it. Inside
an existing application keep the wiring tool it has: adding a port there
is a dependency decision to propose, not to take.

### By hand

The design needs three things from the stack, and a fourth for the bonus;
each is small:

```
src/links/links.ts            interface Links { put(slug, url); get(slug) }
src/links/links.memory.ts     class MemoryLinks implements Links          // main sources
src/links/links.postgres.ts   class PostgresLinks implements Links
src/shortener.ts              class ShortenerImpl implements Shortener { constructor(links: Links, clock: Clock) }
src/wiring.ts                 function wire(choices, config): App        // the only place that says `new`
src/main.ts                   choices from the command line -> wire(choices, config) -> start
test/links.contract.ts        function linksContract(make: () => Promise<Links>)
test/links.memory.test.ts     linksContract(async () => new MemoryLinks())
test/links.postgres.test.ts   describe.skipIf(!postgresReachable)(...)  linksContract(...)
test/shortener.suite.ts       function shortenerSuite(env: () => Promise<App>)   // run with both wirings
```

1. **A composition root**: `wire(choices, config)` builds the graph by
   constructor calls; the choice of each integration point is one branch
   there.
2. **Parametrised suites**: a function, a generic or an abstract class that
   takes a factory of the implementation or of the wired application.
3. **A skip that is visible**: the test framework's own conditional skip,
   driven by the integration check.
4. **A role launcher**, only when the application has several entrypoints
   and its owner wants them in one program: a map from role name to a
   function that takes the wired graph and starts something; `:all-roles`
   starts every service.

## In an existing codebase

- A change inside existing components follows the project's established
  architecture, stack and test conventions. This design applies in full to
  what is new: a new application, a new service of the repository, a new
  component. It is not a licence to restructure what was not asked for.
- A new integration point gets an interface, a dummy in the main sources
  and a contract suite even when the surrounding code has none.
- New logic depends on interfaces even when old logic does not.
- A test of existing code follows that code's test conventions, its mocks
  included. When such a test needs a seam that is not there, propose the
  seam and write the test the project's way meanwhile.
- Where the existing structure prevents this (logic fused with a client
  library, tests that need the network), say so and propose the smallest
  step that introduces the seam. Do not convert unasked.

## Done means

For a new application or service; in existing code, for the components you
added.

- [ ] No component constructs or imports an implementation of another.
- [ ] Every integration point has an interface, a dummy in the main
      sources, a real implementation and one contract suite that runs on
      both.
- [ ] Logic suites run all-dummy and all-real from the same test bodies.
- [ ] The dummy leg needs nothing external and was run; the real leg was
      run, or is reported as skipped with the reason.
- [ ] A new application starts on dummies with nothing external.
- [ ] Where there is a role launcher: every service is a role, and all of
      them start in one process on dummies.
- [ ] No automatic mock in place of a dummy. No `if (test)` in a component.
      No static state.
- [ ] The wiring is checked for every supported combination of choices.

## What goes wrong

- **Real first.** The schema and the client are written before the logic,
  the interface mirrors the vendor API, and the dummy is added later as an
  imitation. Do logic and dummies first.
- **Dummies in the test tree.** The application cannot start without
  infrastructure, the simulation is impossible, and every module writes its
  own fakes.
- **Logic in the adapter.** A validation or a retry policy inside the
  database implementation is never exercised by the dummy leg and is
  silently absent from it.
- **One interface for everything a vendor can do.** Leaks multiply and the
  dummy becomes a second database. Split by what the logic needs; move
  exact-semantics needs into their own narrow interface.
- **A suite per implementation.** Two suites drift apart and the dummy
  stops being evidence of anything.
- **The cross product of configurations.** Test all-dummy and all-real.
- **A green run that skipped the real leg.** Check the count of skipped
  tests where the leg is required.
- **With roles: a role that talks to another role only through the network
  client.** The product can no longer run in one process.

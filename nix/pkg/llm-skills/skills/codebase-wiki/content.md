# A product wiki written from the codebase

Asked to document a codebase, an agent reads part of it and writes what it
met. Each sentence is true and the whole misleads: components are named and
not described, a shared library appears as the three calls the product makes
into it, and every check a build can run passes. This procedure separates
three jobs for each unit of the wiki. A **scout** builds an inventory of the
unit from production source, with evidence on every line. A **writer** who
never opens the source writes the pages from that inventory. A **reviewer**
builds its own lists from the source before it reads either, and compares.
Around them stand the owner's bar in the owner's words, a content standard
that is reviewed before the first page exists, one pilot unit, and a review
of the assembled wiki through three lenses.

The rules come from the records of one campaign on one multi-service backend
(below: the source campaign), in two attempts. The first, agents that read
and wrote in one pass under reviews that started from the pages, was
rejected by the owner on its content and on its build, and ended in its
coordinator's report of failure. The second, the procedure below, produced
about 200 pages, which the owner kept and published; what it left
unverified is under Boundaries. Marks say what a rule rests on: [rejected]
the owner rejected the practice it replaces; [plan review], [pilot], [unit
reviews], [final review], [fix wave] the stage of the second attempt that
showed the need; [one campaign] another record of it; [trial] one later run
of these templates on one small component; [hypothesis] a generalisation
that nobody ran. An unmarked rule stood in the accepted plan and has no
evidence of its own. Nothing here grants authority.

This text can be longer than one read call returns. Read on to its last
paragraph, which begins with "Status:".

**The procedure on one screen**

1. Record the owner's bar, which decisions are the owner's, what counts as
   a defect, and where the defect list and the scratch live (2, 15).
2. Enumerate from the code, at one revision, what exists, what is excluded
   and which state counts as current (3).
3. Write one plan: content standard, units, assignment templates, review
   design, the number of fix rounds, acceptance as commands (4, 5, 6).
   Three reviewers read it before any page is written.
4. Scaffold. The pilot's scout runs first; then the other scouts, while
   the pilot unit goes through the whole cycle and its reviews amend the
   standard before any other writer starts (6, 7, 9).
5. Writers, unit reviewers, fix rounds, rechecks (8, 10, 11).
6. System pages last, a unit of their own, from a system inventory (12).
7. The site, built on a copy beside the content, is installed (14).
8. Three lenses on the assembled wiki, one fix wave, rechecks, and the
   last round as agreed (13).
9. Report what was checked against what, and what nobody read; close what
   the work opened (15).

## 0. Terms, and what is in force already

- **Owner**: who asked for the wiki and accepts it. **Coordinator**: you.
  **Planner**: the agent that writes the plan and amends it after each
  review (5, 9); you, where there are no subagents. **Executor**: an agent
  that carries out a fully specified change (the scaffold, exact
  replacement text, the site builder) and decides nothing.
- **Component**: a part of the product with a folder of its own in the wiki
  (a service or a cluster of services, an application, a tool). **Shared
  code**: libraries and runtime that components are built on. **Entity**:
  a thing a component stores that has an identity and a lifecycle, and
  that its callers name (an account, an order, a job).
- **Unit**: the pages that one scout, one writer and one reviewer produce:
  a component, a part of a large one, or several small ones.
- **Denominator**: a list that the code itself enumerates, against which
  "everything is covered" can be counted (3).
- **Assignment**: the message that starts one agent. **Role file**: what
  every writer, or every reviewer, is told, once, as a file (8). **The
  brief**: `brief.md`, the page-by-page plan that a scout writes for its
  writer (7).
- `subagent-campaign`, which calls an assignment a brief, holds the
  campaign brief, assignments as files, what a pass means, flow measures
  and the coordinator's economy. This skill adds only what a wiki from
  source needs.
- The coordinator writes no page, and puts no statement about the product
  into an assignment: a writer applies what it is told. A ruling is
  allowed (what is in scope, where a fact stands, which finding is
  adopted); a fact about behaviour only as a quotation from a scout or a
  reviewer, with its `path:line`. A correction reaches a page as a
  reviewer's finding with its evidence. [one campaign:
  the first is the owner's rule] [unit reviews: three statements that the
  coordinator had not read in source reached pages through fix writers;
  two of them were the major findings of the final truth review]
- A change to a page after its last review, whoever makes it, goes on one
  list of late changes, which the truth lens reads first (13).
- Models [one campaign: the owner's assignment]: the strongest reading
  model for the planner, the scouts and the reviewers; a cheaper one for
  writers, who read no code.

## 1. What fails, and why it passes review

All from the rejected attempt: 64 review turns, of which 38 opened no
source file.

| Practice | Why it passed | What the owner got |
| --- | --- | --- |
| The agent that reads the code writes the pages in the same pass, ten services in ten minutes | every sentence is true | what one reading happened to meet: facts without the system |
| The next edition is cut from the previous one by a script | every old heading lands in a new file | the old omissions, and text of the older documentation, moved twice |
| A reviewer starts from the page: it picks claims and looks for them in the source | the claims it picked are true | no word on what the page leaves out |
| The closing round confirms that the hash did not change | "two clean rounds" are reached | a pass in which nobody read a page |
| A name on a page counts as coverage, and the writer generates the table of names from the list the reviewer checks | every operation counts as covered | components named and never described |
| The audit enumerates one kind of part, service interfaces | the audit is clean | shared libraries written once from a directory listing and never read again: a full-scale library shown as three of its uses |
| Writers review each other, and the auditor of a unit writes its correction | "independent non-authors" on paper | no reader who had not written |
| Examples and scenarios stand in for the description | it reads well | the story of one flow where the model was wanted |
| The coordinator decides the source format, the dependencies and the build chain alone, and asks about trifles | no check covers it | four build designs thrown away in two hours |

The common cause: every check started from the pages or from the previous
edition, and none from the production modules and their responsibilities.

## 2. The owner's bar

Before planning, write one file of the owner's requirements **in the owner's
words**, and give it whole to the planner and to every reviewer of the plan
and of the assembled wiki. A paraphrase loses the bar. [rejected: the first
edition passed two clean rounds against "every old document maps to a
page"; the owner had asked for a wiki of the product]

Settle, by asking where the owner has not said:

- the reader and the register: a reference that states what exists and how
  it behaves, a guide, or a runbook. They are different products, and this
  procedure makes the first;
- the level of detail wanted and the level not wanted (4.1);
- the layout: the hierarchy, and the page set that every component gets;
- the standpoint: the code as it runs today, or the state after migrations
  in progress are finished; with that, what is excluded (legacy,
  deprecated, test-only code) and by which marker in the code (3);
- independence: whether the wiki may link to, or take text from, older
  documentation;
- what must never appear: environments, hostnames, account identifiers,
  values that belong to an environment, secrets, defects;
- what this project counts as a defect, and where the list of what the
  readers of the code notice goes (15);
- the form: Markdown only or a compiled site, the toolchain it may use,
  and which files may be added to the repository;
- the place: where the wiki lives in the repository, where it is read and
  by whom, and how it gets there; [one campaign: in no plan; the owner
  moved the folder and asked for a link and for hosting after the end]
- the end: how many fix rounds the review of the whole may take, and what
  happens to what the last one leaves (13).

Which decisions are whose [rejected: the coordinator had these reversed]:

- **Yours**, stated in the plan so that the owner can strike them: wording,
  grouping, page titles inside the agreed layout, the split into units, the
  order of work, every ruling between two reviewers.
- **The owner's**, asked with a recommendation while independent work goes
  on: a new dependency or build step, a new kind of file or directory in
  the repository, a change of the source format or of the layout, leaving
  out something a reader would expect to find, the look of the site, a
  commit, a publication.

Show the owner the pilot unit's pages and the first render of the site as
soon as they exist. [hypothesis: in the source campaign the look was
rejected only after everything else was finished]

## 3. Denominators, exclusions, end state

- Pin the revision of the source that the wiki describes. Every scout and
  reviewer reads that revision, and the report names it. [hypothesis]
- List every place where the code enumerates its own parts: build
  definitions (modules, artifacts), interface definitions (services and
  operations: an IDL, OpenAPI, protobuf, route or command tables), entry
  points (processes, roles, jobs), reference configuration (sections),
  schema definitions. For each, the command that lists it and the count.
  These are the denominators of every coverage claim. Entities and
  background processes have no such command: the scout lists them, and the
  reviewer lists them again (7, 10).
- **A kind of part without a denominator gets no review.** A library has
  no service interface: its denominator is the module list of its build
  definition, and what each module offers is described in words (7).
  [rejected: see 1]
- The plan opens with these as "established facts", and the plan's
  verifiability reviewer runs the commands (5). [plan review: several of
  the planner's counts and locations were wrong]
- **Exclusions are entries, not a habit.** The plan names the classes of
  exclusion and the marker in the code that counts for each. Each unit
  keeps `excluded.txt`: name, `path:line` of the line that carries the
  marker, the marker's text. Every coverage check subtracts it; every
  reviewer verifies each entry against its marker. [plan review: a blanket
  ban on a word contradicted a live operation of that name; items "marked
  legacy" had no defined treatment]
- An item without such a marker (a comment, the name of a package, a note
  that something will go) is excluded neither by a scout nor by you. It
  stays in the denominator and on the pages, and goes to the owner as a
  question with your recommendation. [unit reviews: in at least seven
  units an exclusion had no marker of a defined class, or covered code
  that every start runs; one, kept on a comment alone, left a page that
  the final truth review found contradicted by the wiring]
- **Establish the end state from code**: which of two storage layouts, API
  generations or code paths is the one the wiki describes, with the
  evidence, in the plan, for every scout. A process that still starts
  excluded code is described without it, and reviewers are told not to
  raise that. [plan review, pilot]
- A unit's scope comes from the build definition, never from the plan's
  table of units: the reviewer derives it again. [plan review]

## 4. The content standard

One section of the plan. An assignment cites it, or quotes a rule whole:
a rule retold is a rule narrowed (8). The role files below repeat a few
rules on purpose; an amendment that changes one of them changes the role
file too.

### 4.1 Altitude

A page states what a caller, an operator or a maintainer needs in order to
predict the component's behaviour: what is stored and under which key, which
guarantees hold, which limits apply, which errors a caller sees, what an
operator provisions and switches, which contracts other systems consume.
**The test for a detail: if it could change while all of these stayed the
same, it is left out.** [pilot] The scout keeps such a fact in the inventory
and maps it to no page; the writer drops it and lists it.

- Typically out: write order, internal counts and batch sizes, thresholds,
  pool sizes, internal timeouts, index and metric names, method signatures,
  SQL, library versions, test wiring. Internal class names are not concepts:
  a page names modules, services, operations, API types, entry points and
  configuration sections, and describes the rest in words. [unit reviews:
  an architecture page with 23 class names, taken from the scout's
  component list]
- Always in: published data contracts (object layouts, record formats, file
  formats) and every error a caller can see, in a response or stored on the
  outcome of asynchronous work. [pilot: the cut removed one]
- The counterweight: detail is the *how*. What a module offers is not
  detail. A cut that removes a capability brings back the understatement
  that was rejected. [fix wave: a page cut to two fifths of its length lost
  capabilities, which went back as sentences]

### 4.2 Page types with fixed skeletons

Every page has a type, and every type a skeleton: a fixed list of
second-level headings, in order. One table in the plan is the only list:
assignments cite it, and the headings that the gate prints are compared
with it. [plan review] The plan also gives the columns of every table that
recurs on a page type. [final review: one recurring table had ten sets of
headers across components, another eleven]

The types of the source campaign, a service platform:

| Page | Headings |
| --- | --- |
| component overview | Purpose · Top view · Components · Entities · Dependencies · Pages |
| component services | Service catalogue · Capabilities · one per operation group · Limitations · Gotchas |
| component architecture | Components · Request handling · Data ownership · Consistency and concurrency · Background processing · Interactions · Failure behaviour · Design decisions · Extension model (only where the component has extension points) |
| component deployment | Entry points · Process topology and scaling · Required infrastructure · Configuration · Health and diagnostics · Operational notes |
| entity | Definition · Structure · Lifecycle · Operations · Rules and limits · Related entities |
| shared-code family | Purpose · Modules · one per module group, each module a subsection (provides, requires, test support, limitations) · Used by |
| root | purpose and system map; catalogue of components; system architecture (layers, call matrix between components, shared infrastructure, authentication path, shared data, main flows) |

- What stands under a heading, in this order:
  1. The component has the thing, and this page is the home of its facts
     (4.3): the facts.
  2. The inventory establishes that the component has no such thing: one
     sentence that says so. Where the plan marks the heading optional, the
     sentence stands under a neighbouring heading and the heading is
     omitted. [pilot: forced sections were filled with noise]
  3. The facts have their home on another page, or only a filler would
     stand there: the heading is deleted with its content, mandatory or
     not, and the writer reports the deletion. [one campaign: sections
     that held only a pointer, in nine wordings; about 60 filler lines
     after the fix wave; a heading deleted as empty came back as a missing
     section]

  A heading for which the inventory has neither facts nor an established
  absence is a defect of the brief: reported, never filled. Headings that
  are lists of links by purpose are not pointers in this sense, each entry
  being a phrase and a link: an overview's Components, Entities,
  Dependencies and Pages; Used by; an entity's Operations and Related
  entities.
- Operations are grouped by purpose, one table row per group; operations
  with different results never share a row. [pilot: a merged row stated a
  wrong result]
- An operation is named as its caller names it: the operation of an IDL, a
  method and path, a command. Where the interface declares no names, the
  names of the code that serves it are internal. [trial]
- An extension point is a place where the component dispatches over
  implementations chosen by configuration or by data.
- An entity page's Operations names the operations that act on the entity,
  a phrase and a link each; what they do stays on the services page.
  [trial: the skeleton, one home per fact and the rule on pointers pulled
  three ways]
- Another kind of product needs other types. Fix them the same way before
  fan-out and try them on the pilot. [hypothesis]

### 4.3 One home per fact

Each kind of fact has one home page type; a second mention in the folder is
a link, not a sentence. [pilot: one failure was stated six times and every
limit three times]

| Fact | Home |
| --- | --- |
| purpose, top view | overview |
| capabilities, operations, operation-level limits, caller-visible surprises | services |
| an entity's definition, lifecycle, rules and limits | its entity page |
| components, flows, storage, consistency, failure behaviour, decisions | architecture |
| what an operator provisions, configuration sections, health checks | deployment |
| the value of a limit, with its configuration key | the home of the limit; deployment's configuration table names sections and keys, and carries no values |
| published data contracts | the page of the entity they carry; files an operator provides, deployment; any other, architecture under data ownership |
| behaviour every component inherits from shared code | the shared code's page; a component names it in one linked sentence |

### 4.4 Editorial rules

- Declarative, third person, present tense, in table cells too: a purpose
  cell reads "Returns the …", not "Return the …". No imperatives to the
  reader, no procedures, no scenarios or personas, no advice. A flow is
  given as the stages of the system, not as the story of an actor.
  [rejected] [final review: 444 cells of one component's operation tables
  stood in the imperative; the gate looked for eight verbs]
- A page states what is: no history and no plans ("formerly", "no longer",
  "will be removed"). A name of the product that contains a banned word is
  used as it is, and exempted in the gate. [unit reviews: seven of 28
  writers changed wording to pass a word filter, and one of them left a
  true variant off its page]
- **Model before facts.** Every list or table of rules, limits, failures or
  variants follows a paragraph of at most five sentences that explains the
  mechanism its items belong to: what is stored, under which key, what a
  call does, which guarantee holds. Each item then reads as a consequence
  or an exception. Without it a page is a catalogue of facts, tabulated.
  [pilot]
- A page states facts about the system, never about its sources: no "a code
  comment says", "the code gives no reason", "according to the inventory".
  [pilot]
- Limits: one item per limit, "condition → behaviour", with number, unit and
  either "fixed in code" or the configuration key. Scope every rule exactly:
  which operations, read or write, which caller. An exception list is not
  presented as complete unless the inventory says so. No cause the inventory
  does not give. [unit reviews]
- Design decisions: only choices that shape the model, "choice because
  reason", with the reason evidenced. A choice without one is a plain fact
  in its section. [pilot]
- Tables for three or more items that share attributes; prose for
  behaviour, cause and reason. One fact per cell and per list item. [final
  review: two facts joined in 454 places, 309 of them table cells]
- One name per concept across the wiki. The plan fixes the names of what
  crosses components before fan-out [hypothesis]; each unit keeps
  `terms.md` (term, meaning, the single name, banned synonyms). Names from
  code in code formatting, exactly; prose uses the plain word. [final
  review: seven concepts that cross components had several names, one of
  them in 41 places]
- Diagrams: one concern and one level of abstraction each, at most 15 nodes,
  nodes named as the text names them, edges labelled with a verb, a sentence
  before each that says what it shows.
- Lengths: upper bounds only, per page type, or per repeated section where
  a page grows with the component. A minimum is met by padding. [pilot] An
  overshoot means facts on the wrong page. [one campaign, in words outside
  tables and diagrams: overview 700, architecture 1,500, deployment 900,
  an entity page 900, the prose of one operation group 150]

Model before facts, on an invented component. A catalogue:

```
## Limitations
- An order holds at most 100 lines.
- A cancelled order cannot be changed.
- Concurrent updates can fail.
```

The same facts after their model:

```
An order is one record under its id, with its lines inside the record. A
change replaces the record, and succeeds only if the stored version is the
one the caller read.

- More than 100 lines → the change is rejected (fixed in code).
- The stored version differs → the change fails with `VersionConflict`.
- The order is cancelled → every change is rejected.
```

### 4.5 Independence, and what stays off the pages

- Where the owner wants an independent wiki: no link or path that leaves it,
  no text from older documentation. Scouts and writers do not open the older
  documentation or the pages they replace: a comparison with them imports
  their omissions. [rejected] One final check compares pages with the older
  text by ten-word sequences and inspects every hit. [one campaign: an
  acceptance criterion that was reported as not run]
- Code defects and security observations stay off the pages and go to a
  separate list (15). A page states behaviour neutrally. It never asserts a
  check the code does not perform, and no sentence exists only to say that
  something is not enforced.
- The exception: where a name that the page must use (an operation, a
  setting) promises what the code does not do, the page states what the
  code does, in the fewest neutral words. The defect goes on the list with
  the pages that depend on it, and the owner decides whether the code is
  corrected first. [trial: a setting that changes nothing had been written
  up as what its name says]
- From configuration, the names of sections and keys; from the reference
  configuration that ships with the code, also the default of a limit,
  stated with its key. A default or a bound that the code defines is a
  fact. [trial] Never a value that belongs to an environment (a hostname,
  an account identifier, a credential, key material), on a page or in a
  report: reference configurations can hold literal credentials, and a
  report names the location and nothing else.

## 5. The plan and its review

One file: the owner's file, by reference (2); established facts and the
revision (3); content standard (4); units, order and capacity (6);
assignment templates (below); the site (14); review design and the number
of fix rounds (10, 13); acceptance as commands whose exit status is the
verdict; judgement calls taken, for the owner to strike; the disposition of
every review finding.

Before any scout or writer starts, three independent reviewers read it, one
lens each, and each gets the owner's file:

- **Coverage and structure**: can the acceptance commands tell "named
  somewhere" from "described"? Has every part of the product an owner and a
  home?
- **Verifiability**: are the established facts true (run the commands), do
  two criteria contradict, has every class of thing a defined treatment, can
  two writers collide in one file?
- **The reader**: does the standard forbid, by name, what the owner already
  rejected, and does it ask for what a reader needs (the why, the model)?

The planner amends with a disposition table (finding, adopted or rejected,
where), and the same reviewers recheck. [one campaign: all three returned
"changes required", 21 findings above nit; one amendment round and one
recheck. In the rejected attempt 26 plan reviews took a median of under
ten seconds, and 14 ran no command]

## 6. Units, ownership, order

- A table: unit, the files it writes, its source scope, the interface
  definitions it covers, size. Split a component that is too large for one
  reader; group small ones and state the basis. The system pages are a
  unit (12). [one campaign: components under 1,000 lines were grouped; one
  of tens of thousands of lines and dozens of services was split three
  ways, a library about half its size two ways]
- File ownership is disjoint. Where units share a folder, each file has one
  owner, and the unit that owns the folder's deletion list runs last.
- **Scaffold**, by one executor before any writer: a stub for every page
  that the plan names, so that links resolve while units are written in
  parallel; the validator in the state in which writers will run it (the
  site builder's, or for Markdown alone a check of links and headings);
  the gate (11), adapted to the standard, with every check shown to fail
  once; the deletions that no unit owns. Deletions are explicit per unit.
  [plan review]
- A unit's page set is fixed when its brief is vetted (7): an executor
  adds the stubs of the pages that the brief introduces, entity pages
  above all. Across folders, links go to pages, not to headings, until the
  pages are stable. A fix writer that adds, splits or renames a page
  reports the old and the new address; an executor repoints the links in
  other units, and what that changes on reviewed pages goes on the list of
  late changes (0). [unit reviews: validator runs listed 21 to 63 errors
  from other units' folders; 22 of 28 writers reported broken links from
  other folders; a page split in a fix round left links to the wrong page
  until the final review]
- The validator names the file of every error, so that a unit can read its
  own. Nobody edits it while writers run: work on the site builder happens
  on a copy (14).
- Capacity: a cap on concurrent agents counts the agents that agents
  start. [one campaign: against a cap of twelve, 20 ran at once while two
  scouts had four helpers each; two stops at a usage limit ended 22 runs,
  and the first cost 33 minutes]
- Order: scaffold → the pilot's scout → the other scouts ∥ the pilot (9) →
  writers → unit reviews → system pages → the site builder installed →
  build → three lenses → fix rounds → acceptance.

## 7. Scout

Read-only; writes only under its scratch directory. The template below lists
its outputs. What makes them work:

- **Evidence on every line, and evidence is code that runs.** An inventory
  line ends in the `path:line` that performs the behaviour. A comment, a
  documentation string, a name, a declared dependency or a class that
  nothing starts establishes no behaviour. [unit reviews: the recurring
  errors of scouts: a comment recorded as behaviour, code that no entry
  point starts recorded as a process, a declared dependency recorded as a
  call] What was not read in code is marked `[inferred]`. An absence is
  evidenced by the search that found nothing: the command and its scope.
  [trial]
- **Check lists are the unit's denominators**: one exact name per line, as
  it will appear on a page. The gate greps them (11), so a list holds only
  names that a page must carry: no internal classes, no list of a
  library's public symbols. [final review: lists of 100 to 300 names per
  shared-code unit were enforced by the gate and by unit reviewers; those
  pages then held 175 method signatures, all component pages five]
- **The brief maps every check-list line to a page and a heading; an
  unmapped line is a defect of the brief.** It lists facts by inventory id
  and retells none: a brief that retells is a second inventory with errors
  of its own. [unit reviews: the briefs were as long as the inventories;
  of 137 findings whose origin a reviewer named, 45 named the brief and
  not the inventory] [trial: the brief came to a quarter of its inventory]
- The return names the **facts not established**. They become questions,
  not prose. [one campaign: the reason for a dependency that a scout had
  listed as not established was later written onto that component's page
  as a call, and was false]
- For shared code the scout describes what each module offers, in full; the
  product's uses are a short secondary list. [rejected]

Vet a brief before its writer starts [unit reviews] [trial: a brief that
was clean by count had all of these]: the counts against the denominators;
every list line mapped; lists that name internal classes where a reader
needs a responsibility; code observations written as "gotchas", which
belong on the defect list; each exclusion with its marker; a fact mapped to
two pages or to a page that is not its home (4.3); a table column that the
inventory cannot fill; what the scout corrected in your own assignment; and
every `[inferred]` fact that the brief puts on a page. Before the writer
starts, such a fact is established by the scout, put to the owner, or
struck. [unit reviews: writers left inferred items out as told, and
reviewers then found some of them true and missing]

Your rulings go to the scout, who amends the brief, the inventory and the
lists in place: a ruling in a side file leaves them stale. The reviewer's
assignment lists the rulings, so that it does not raise them. [unit
reviews: later decisions reached neither the briefs nor the check lists:
two briefs still told the writer to state defects, which became major
findings, and reviewers had to explain the gate's misses] [trial: the
same, with a decisions file]

## 8. Writer

Never opens the source, the older documentation or the pages it replaces;
writes only its own files. Template below. A writer that cannot open the
source cannot add what it happened to meet there, and what the inventory
does not support comes back in its return, which is the first review of
the brief. [unit reviews: 27 of 28 writers returned a list of unclear or
conflicting rules; 14 dropped or narrowed claims of the brief that no
inventory line supported]

One role file for writers and one for reviewers exist as files; an
assignment names the unit and points at them. What a review teaches all
units is added there once ("rules that reviews of earlier units added") and
sent to the agents already running. [unit reviews] A rule is cited or
quoted whole, never retold. [final review: a ban on joining two facts
reached writers as a ban for list items, and a fix writer left the table
cells alone on those grounds]

## 9. Pilot

One unit of middle size goes through scout, vetting, writer, unit review
**and a separate review of style** before any other writer starts.

- Its scout runs first and alone. The scout's return and your vetting amend
  the scout template before the other scouts start; what the pilot's first
  unit review finds wrong in the scout's files amends it again, and goes to
  the scouts already running. [trial: the first scout's return named
  thirteen defects of the template] [hypothesis: in the source campaign
  the scouts started beside the pilot's writer, and every unit then needed
  fixes for errors of its scout]
- The style reviewer returns two lists: fixes for these pages, and
  amendments to the standard and the templates, ready to paste. The
  planner applies the second list and marks what changed. Briefs already
  written are not redone: the plan gains a short "delta for writers" that
  says how to apply the new standard to an older brief. [pilot: the pages
  had passed the gate and still read as the rejected catalogue of facts,
  now in tables; 4.1, model before facts, one home per fact, no statements
  about sources, upper bounds and the optional heading are its amendments;
  the first unit review also returned seven defects of the plan's own
  templates]

## 10. Unit review and fix rounds

The reviewer trusts neither the scout nor the writer. The template below
gives its five steps, and **their order is the method**: its own lists from
production source first, before it opens the scout's files or the pages;
then the pages; then the scout's files; then the gate; then a judgement as a
reader. A reviewer that starts from the scout's lists inherits their gaps,
and one that starts from the pages checks what is there. [rejected, plan
review]

- **Expect changes, and expect the errors to be the scout's.** [unit
  reviews: all 29 first reviews required changes, 3.4 findings a page; of
  the 52 major findings in the 15 reviews read in full, 49 traced to the
  scout's inventory, brief or lists and one to the writer] [trial: 14 of
  23 findings traced to inventory lines, one to the writer] The reviewer
  reports the scout's errors apart; they amend the scout template and go
  to the scouts still running.
- **The reviewer's own lists pay where a list needs judgement.** [unit
  reviews: they differed from the scout's in at least 21 of 29 reviews:
  hardly ever in lists that both had extracted from interface definitions,
  mostly in entities, processes, exclusions, components and configuration
  sections]
- **Sampling leaves errors.** The template verifies in full the sections
  where a wrong statement costs most, and samples the rest. The plan says
  which pages get every sentence checked; the report names the others as
  sampled. [fix wave: see 13, step 4]
- After the pilot, the writer and the reviewer of every unit get the
  pilot's reviewed pages as the model of altitude and register: a unit
  reviewer sees one unit, and the standard shows only by comparison.
  [final review: the altitude of the shared-code pages and the mood of one
  component's tables were found only there; for reviewers a hypothesis]
- A fix round goes to a writer with the review as its source of facts and
  your ruling on each disputed finding, and nothing of your own (0). A
  correction that needs a fact the review does not give goes back to the
  reviewer. [unit reviews: told to replace the values of an example with
  typed placeholders, a writer guessed the types, twice]
- **A fix round writes new errors**, and so does a reviewer's replacement
  text. The reviewer who raised the findings rechecks, and reads every
  changed passage against source again, not only its findings. [pilot: the
  recheck that confirmed every fix found seven new errors in the rewritten
  prose] [unit reviews: at least 11 of 29 second reviews reported an error
  that the fix round had made; twice the wrong text was the reviewer's
  own; a recheck took a median of 97 seconds, a first review 472]
- Agree the number of fix rounds beforehand; the source campaign ran one or
  two per unit. What the last recheck still lists is applied by an
  executor as the reviewer's exact text, and recorded as "applied
  verbatim; not re-reviewed" (`subagent-campaign` 2).
- **A unit is closed when its reviewer's last verdict is a pass on the
  pages as they stand.** Any other state is recorded in the reviewer's
  word with what followed ("changes required; text applied verbatim, not
  re-reviewed"), and the changed passages go on the list of late changes
  (0). [unit reviews: pages changed after the reviewer's last report in 26
  of 29 units; the ledger, the coordinator's record of units and verdicts,
  listed as closed with a pass two units whose last verdict was "changes
  required"]

## 11. The gate

Mechanical; run by the writer before returning, and by the reviewer on its
own lists. Template below. Its exit status is its verdict. It fails on a
page that is missing or empty, on a check-list name that stands on none of
the unit's pages (the exclusions subtracted), on a list that is named and
missing or without a name, and on the banned wording that its patterns
list. It prints the headings and the word count of each page, to be
compared with the plan's tables. It shapes the pages: a name on a list is
pulled onto a page (7), and a writer words around a banned word (4.4). The
validator (6) runs beside it.

- A clean gate is necessary and proves little: it cannot tell a described
  component from a named one. [unit reviews: one unit passed every
  mechanical check and had four major findings, all found by comparison
  with source] [trial: a clean gate, then 23 findings]
- Show that each check can fail before relying on it (6): plant one
  violation per list and per pattern, see it reported, remove it. [unit
  reviews: gates printed misses for names that stood on the page in
  another form, and one reviewer reported a gate that had passed vacuously
  on a list of display names]
- The name check is per unit. Where one page is the home of a name, check
  that page. [unit reviews: four operations missing from their page passed
  through mentions elsewhere in the folder] Where one word is a service,
  an operation and a configuration key at once, one mention satisfies all
  three. [trial]

## 12. System pages

Last, when every component unit is closed, or has used up its agreed
rounds and has its state recorded (10); and a unit like the others: scout,
writer, reviewer. The **system scout** builds from source, not from
the pages: the call matrix between components (client, transport, the call
site as evidence), the shared-infrastructure matrix, data that more than
one component reads or writes, the authentication path, the main flows.
Then it compares these with the Interactions and Dependencies sections of
the component pages and lists every contradiction with the side that source
supports. The root pages are written from this, and may link to headings
in the component folders, which are stable now.

A contradiction is a finding against the component's unit. It goes to that
unit's reviewer to confirm, and then to a fix round; or an executor applies
that reviewer's exact text, and the passage goes on the list of late
changes. [one campaign: one row of the system scout's matrix rested on a
declared dependency; the coordinator had another unit's writer put it onto
a closed page of the component, and the final truth review found it false
on three pages]

## 13. Review of the assembled wiki

Three reviewers, each with the owner's file, the plan and one lens, on the
whole wiki. Their assignments give the true state of every unit: its
reviewer's last verdict, and what changed afterwards. [final review: the
lenses were told that every unit had passed; 17 of 29 last verdicts were
"changes required"] Section 3 of `subagent-campaign` applies; the concerns
here:

- **Coverage and structure.** Per component, lists services, entry points,
  stores and processes from source and finds each on the pages; every
  module of the shared code; skeletons; pairs (A says it calls B, B lists
  A); root matrices against component pages; altitude in both directions
  and across folders: pages at the level of an API reference, pages too
  thin. A pass shows a coverage table per component without gaps, and the
  pairs checked. [final review: no gap in coverage; nearly all its
  findings were disagreements between folders]
- **Truth.** First every passage on the list of late changes (0); then its
  own sample by risk, at least eight statements per component and fifteen
  per shared-code folder; then the known doubtful points and the
  independence checks. A pass shows an audit table of every checked
  statement with verdict and evidence, and what it could not verify.
  [final review: of 46 passages that nobody had re-read, 11 were
  defective; its sample of 99 statements added five]
- **The reader.** A sweep by scripts that are kept and run again at the
  recheck: banned constructions, two facts joined in one cell or item, verb
  mood per table, header variants of one table, name variants of one
  concept, long sentences, sensitive strings (location only). A full read
  of the root pages and of several folders of different sizes, and one
  page of every other folder; first sentences, page lists against files,
  link text against target titles; the site in a browser at a phone width
  and a desktop width. Each finding comes with its place, its text and the
  exact replacement; a pattern with its count, its places and the rule.
  [final review: its five major findings were patterns, found by counting]

What a lens calls verified is its sample. [final review: one lens listed
as checked a statement that another showed false in the same round]

Then:

1. **Hold every fix until all three have reported.** They touch the same
   pages.
2. Write a decisions file that binds every writer of the wave and wins over
   the reports: one ruling per conflict and per question. On what is true
   the truth lens wins; on what belongs on a page, coverage and structure;
   on wording, the reader. It is a file of its own because it binds
   writers across units.
3. **One wave of edits in place**: writers on disjoint folders, who read no
   source. They never rewrite a page, touch no sentence that no finding
   names, use the report's replacement text verbatim, and where a report
   gives no text make only a mechanical change or leave the item and report
   it. A style edit never changes a fact. Each lists every sentence of its
   own. A page that needs new facts or a new shape is no wave edit: it goes
   back through scout, writer and reviewer (7, 8, 10). [fix wave: 21 pages
   were rewritten whole by writers who read no source; turning identifiers
   into prose made two major errors, and mechanical splitting of joined
   facts about 150 minor ones]
4. Rechecks: each lens rechecks its findings and reads what the wave
   changed; a page that was rewritten after all gets a fresh reader, who
   checks every sentence against source. Expect "changes required" again.
   [fix wave: all six rechecks required changes; the fresh readers found
   119 errors in 1,618 statements of the shared-code pages, 12 of them
   major, and nine of the twelve had stood since the first writers, through
   unit review and the wave]
5. The last round, as agreed (2): a second round of edits in place with
   exact text, confirmations by the same readers, then one executor who
   applies verbatim what the confirmations still list. That application is
   recorded as "applied verbatim; not re-reviewed" (`subagent-campaign` 2),
   and nothing is edited after it. `subagent-campaign` 3 plans one fix round;
   plan two here. [one campaign: three fix rounds and four review rounds
   at this stage; 31 of the last 59 corrections had no confirmation, three
   hand edits followed the last read of their pages, and the record said
   that all lenses had passed]
6. Run the plan's acceptance commands on the final tree, then rebuild. A
   criterion that was not run is reported as not run, and one that fails
   as failed. Where a failure blocks the build, an executor makes the
   smallest correction, the lens concerned reads the changed passage, and
   the report names it; any other failure goes to the owner.

## 14. The site

Where the wiki is compiled into a site:

- **The shape of the build is the owner's** (2). Propose the smallest:
  sources stay Markdown that reads well unrendered, with a small header for
  what the build needs; the folder holds the sources and one generated
  file; one builder script, started by the project's task runner, with what
  the development environment already provides; an outside tool is run
  pinned, not installed into the repository; diagrams stay text and are
  rendered at build time. When a requirement makes the present design
  impossible, bring options. [rejected: each constraint was answered with a
  larger change nobody had asked for (no dependencies → diagrams stored as
  pictures; keep the diagram sources → a bundled renderer of 3 MB; one
  output file → the sources converted to HTML), and each was thrown away]
- **One authoring contract**: a document that is the author's manual and
  the list of what the builder enforces. Header fields, the Markdown
  subset, links (relative, to a file and a heading that exist), the diagram
  subset, how a path becomes an address. Assignments cite it. Navigation
  is derived from the files: adding a page edits no script.
- **The builder is the writers' validator.** It reports every error of a
  run with its file, exits non-zero and leaves the output untouched. A
  check mode validates, builds in memory, compares with the file, reports a
  stale output as its own last line, and never writes.
- **The output needs nothing**: styles, scripts, pages and pictures inline;
  system fonts; a content-security policy that forbids the network;
  addresses by fragment, so that no server has to route; storage access
  guarded, so that the page opens from a file. [one campaign: the one file
  went to three hosts within minutes; each took something away (rendering,
  downloads and deep links, storage) and none broke it]
- A designer writes a specification; an executor implements it on a copy of
  the builder and the pages; it is installed once, when the writers are
  done.
- **The look is the owner's, and the rules for page text are not rules for
  the look.** An edition or a site whose look the owner approved is the
  bar: the designer and the design reviewer get it, and the review says
  where the new one is better and where worse. Show the first render before
  the design is reviewed in depth, and look at the screenshots yourself.
  [one campaign: the plan ordered the illustrated cover of the earlier
  edition removed, the designer's assignment asked for restraint, and the
  reviewer never saw the edition the owner had liked; every check passed,
  and the owner rejected the look of the result]

Checks of the site, and what each caught [one campaign]:

| Check | Caught |
| --- | --- |
| runs on a copy with seeded defects and a sentinel output: every error reported with its file, the output untouched | errors hidden behind the first one; input accepted in silence |
| a scan of the output for anything fetched from outside | a web-font import inside every rendered diagram |
| links checked against the source files and their headings, not against the rendered page | a missing page whose name matched an element of the page |
| a script over every page and every table, at a phone width and a desktop width | sideways scroll on seven pages; 168 tables with names broken across lines |
| printing to a real file, not print emulation | tables that lost columns and rows; 58 of 137 diagrams clipped |
| fixtures for the builder, proved on deliberately broken builders, before it is refactored | 9 of 10 broken builders; comparing the built site byte for byte caught the tenth |

## 15. By-products, state, the end

- **Defects.** Scouts and reviewers read much production code, and notice
  defects. What counts as one, and where the list goes, was asked before
  the first scout (2). [one campaign: the reports put first the class that
  the owner then ruled out] The scout and the reviewer of a unit each
  write a `defects.md` in their own scratch folder when a finding is made,
  and you merge these into one defect list at the place the owner named.
  One entry per finding: component, title, description, kind, severity,
  evidence `path:line`, "read from code, not reproduced". [one campaign:
  findings lay in at least six kinds of places, and a list compiled
  afterwards from the reports lacks three of the first five that were
  recorded; the file per unit is a hypothesis]
- A finding is told to the owner as a defect after its cited line has been
  opened again. The defect list marks each entry checked or not, merges
  duplicates and names the claims that the source refuted. [one campaign:
  a claim told to the owner twice was false, and four more were narrowed]
- Before anything is filed in a tracker, tell the owner the count and what
  it counts: everything anyone noted, not confirmed defects. Report it
  grouped by component, then severity, each entry with one sentence of
  description and one, written for this report, on what fixing it gains.
  [one campaign: 271 entries were filed at once; the owner then asked for
  that report]
- What a scout keeps verbatim although it looks wrong, such as a misspelt
  identifier, goes on the list too. [one campaign: copied onto four pages,
  never reported, found by the owner after publication]
- **State.** A campaign of this length outlives your context several
  times. What must survive is written to a file when it arises: decisions,
  questions for the owner, defects, late changes. A cumulative list is
  built from those files, never from memory. [one campaign: ten
  compactions; a list written from context lost findings that an earlier
  note held, and the checkpoint notes were never read back] Scratch lives
  where a reboot does not clear it; outside it, a copy of the tree as it
  was before the first change. At an interruption record what is done,
  what was running and may be cut off, and what has not started. After a
  resume read an agent's result from its file, and continue an interrupted
  agent instead of replacing it; a writer re-reads its pages first,
  because some of its edits may be on them.
- **The record uses the reviewer's word** (10): in the ledger, in the next
  agent's assignment and in the report. A count is taken from the list,
  not from an agent's summary. [one campaign: the ledger, the assignment
  of the final reviewers and the last message each said "passed" over
  verdicts of "changes required"; an executor reported 66 corrections and
  listed 59]
- **The report.** Per unit: who compared it with source, the last verdict,
  the rounds. Then: what was sampled and not read in full; what was changed
  after its last review; which acceptance commands were not run; the
  decisions you took for the owner, with the exclusions first; what is on
  the defect list; what is not done. "The build passes, the links resolve
  and every name is on a page" is a statement about packaging, and is
  reported as that. [rejected]
- **The end** [one campaign: the owner had to ask for each]: the change
  set, file by file; the wiki's final place; what the new folder does to
  the repository's other tooling (a changelog script, linters, search),
  checked; stale paths, stray files, names of the tools that wrote the
  pages, leftover processes; the scratch, with a word on the evidence that
  dies with it; a copy that the owner can open where the owner is, which is
  a link and not an attachment; a commit message in the repository's
  convention, proposed and not made.

## 16. Small wikis, and no subagents

- One component, a few pages: keep the three jobs and their order, drop the
  campaign. Inventory with evidence and check lists; pages written from the
  inventory alone; then lists built again from source and compared.
- Without subagents, play the roles in that order, do not reopen the source
  while writing, and say in the report that the review was not independent.
  [hypothesis]
- To audit documentation that exists: 3, then the reviewer of 10 per unit
  with the pages as they are and without its step 3, then the three lenses
  of 13; a fix wave only where corrections were asked for. The reviewer's
  own lists are the audit. [hypothesis]

## Assignment templates

Fill the angle brackets; give paths in full. The plan's standard is cited,
never pasted. The rules of the writer's template and the steps of the
reviewer's become the two role files (8); an assignment then names the
unit and points at its role file. The assignments of the planner, the plan
reviewers, the pilot's style reviewer, the system scout and the lenses are
built from 5, 9, 12 and 13.

Scout:

```
You are the scout for unit <UNIT> of <WIKI>. You do not edit the repository; write only
under <SCRATCH>/<UNIT>/. Read <PLAN>, sections "established facts" and "content standard".

Goal: an inventory of <UNIT> built from production source at <REVISION>, and a
page-by-page brief from which a writer who never opens the source can write <PAGES>.

Scope: <PATHS>. Derive the module list from <BUILD DEFINITION>, not from this message.
Follow calls into shared code as far as a statement of yours depends on them.
Interface definitions: <PATHS>. Exclude tests, <EXCLUSION CLASSES>, and members marked
<MARKERS>, and nothing else: what looks dead or old without such a marker stays in, and
you name it in your return. Describe the end state given in the plan. Do not open <OLDER
DOCUMENTATION> or the current wiki pages. From configuration read the names of sections
and keys, and from the reference configuration that ships with the code the defaults of
limits; copy no value that belongs to an environment (hostname, account, credential,
key) anywhere.

Evidence is code that runs. A comment, a documentation string, a name, a declared
dependency or a class that nothing starts establishes no behaviour: cite the line that
performs it and, for a process or a handler, the line that starts or registers it.

inventory.md: numbered sections, one fact per line with an id, every line ending with
evidence `path:line`; mark what you did not read in code [inferred]. The evidence of an
absence is the search that found nothing: the command and its scope.
 1 modules -> responsibility
 2 entry points -> what each starts -> kind -> required infrastructure
 3 interface: service -> audience and authentication -> operations grouped by purpose
 4 entities -> structure (conceptual) -> lifecycle -> store -> retention
 5 design decisions with their evidenced reasons; extension points
 6 background processes -> the entry point that starts each -> trigger -> period -> effect
 7 interactions with other components and external systems (client, transport, direction,
   the call site)
 8 published data contracts
 9 configuration: section -> what it controls
10 limits, consistency rules, surprises: "<condition> -> <behaviour>", with the error a
   caller sees, number, unit, fixed in code or the configuration key
11 health checks and diagnostics

Check lists, one exact name per line as it will appear on a page and nothing else on the
line: <LIST FILES, NAMED AS IN CODE AND PROSE OF THE UNIT'S GATE>. Only names that a page
must carry: no internal classes, no list of a library's public symbols. An operation is
named as its caller names it (the operation of an IDL, a method and path, a command), not
as the code that serves it.
excluded.txt, tab-separated: name, path:line of the marker line, the marker's text. Write
it also when nothing is excluded: then it is empty.
terms.md: term, one-sentence meaning, the single name pages use, banned synonyms; take the
names that the plan fixes.

brief.md, for each page: file, title, the mandatory headings of the plan in order, your
subsections, the facts under each heading as inventory ids, absence sentences where the
inventory establishes absence, the columns of each table as the plan gives them, diagram
specs (nodes, labelled edges), permitted links. Map every check-list line to a page and a
heading. List inventory ids, not sentences: the brief adds no fact and retells none. Map
a fact to one page, its home in the plan; where another page needs it, write "link to
<page>". A row that groups operations cites the inventory line of each. Facts below the
altitude test map to no page.

<ONLY FOR A UNIT OF SHARED CODE:> Describe what each module offers, in full, not the part
this product uses; the product's uses are a short secondary list.
defects.md, never the brief: what in the code looks wrong, one entry each: component,
title, what the code does, why it looks wrong, kind, severity, evidence `path:line`,
"read from code, not reproduced". Also what you keep verbatim although it looks wrong,
such as a misspelt identifier.

Return: summary, page list, the count of each check list with the command that produced
it, exclusions, what you left in although it looks dead, facts not established, every
[inferred] fact that the brief needs, what in this assignment proved wrong.
```

Writer:

```
You are the writer of unit <UNIT> of <WIKI>. Write only <PAGES>; delete only <DELETES>. No
other file of the repository. Never open source code, <OLDER DOCUMENTATION> or the content
of pages you replace.

Read, in this order: <PLAN> sections <STANDARD>; <WRITER ROLE FILE>; in <SCRATCH>/<UNIT>/:
brief.md, inventory.md, terms.md and the check lists; <AFTER THE PILOT:> as the model of
altitude, register and layout, the reviewed unit <PATH>.

State only facts that the inventory establishes; in a fix round also facts that a review
quotes with `path:line`. Leave out what is marked [inferred], and list it. A heading for
which the inventory has neither facts nor an established absence: report it, do not fill
it. A heading under which only a pointer or a filler would stand: delete it, and report
the deletion; the plan's lists of links by purpose are not pointers. Never pad: there are
no minimum lengths. Before every list or table of rules, limits, failures or variants
write the paragraph that explains the mechanism its items belong to. Never mention the
code, the inventory or the brief on a page. Defects stay off the pages. A correction that
needs a fact you do not have: do not guess, report it. The plan overrides the brief;
where they disagree, say so.

Then run <VALIDATOR> and <GATE> on your files and fix every hit by correcting the page,
never by wording around a pattern: report a pattern that forbids a true statement. Errors
in other folders belong to writers running beside you: leave them, and report links from
other folders that your deletions break.

Write your return to <SCRATCH>/<UNIT>/writer-return.md and give its summary: files written
and deleted, the files you read, the heading list of each page, word counts, facts left
out and why, every conclusion of yours that no inventory line states, headings deleted or
reported, gate and validator output, every rule that proved unclear.
```

Unit reviewer:

```
You are the independent reviewer of unit <UNIT> of <WIKI>: <PAGES>. You do not edit the
repository; write only under <SCRATCH>/reviews/<UNIT>/: your lists in lists-<N>/, your
report in review-<N>.md. The pages were written by a writer from a scout's brief; neither
is trusted. Your lists, built from production source before you read anything else, are
the comparison this review exists for.

Standard: <PLAN> sections <...>; <REVIEWER ROLE FILE>. Decisions in force, not to be
raised: <THE UNIT'S RULINGS, WRITTEN OUT HERE>. <AFTER THE PILOT:> the reviewed unit <PATH>
shows the altitude and the register that passed.

1. FIRST, without opening anything under <SCRATCH>/<UNIT>/ and before reading the pages,
   build your own lists from production source at <REVISION>: <DENOMINATORS>, one file
   each, named <AS IN CODE AND PROSE OF THE UNIT'S GATE>, one name per line as a page
   would carry it. Take the scope from <BUILD DEFINITION>; read shared code as far as a
   statement about this unit depends on it. Exclude tests and <EXCLUSION CLASSES>; note
   every marker you meet. Your report opens with these lists.
2. THEN read the pages and compare: missing / wrong / unsupported. Verify EVERY statement
   under <SECTIONS STATING LIMITS, SURPRISES, CONFIGURATION, BACKGROUND PROCESSING,
   CONSISTENCY, FAILURE BEHAVIOUR, DESIGN DECISIONS, ENTITY RULES> and every model
   paragraph; <ON THE PAGES THE PLAN NAMES: EVERY SENTENCE>. Sample at least 10 other
   statements per page: numbers, access rules, ordering, lifecycle transitions, diagram
   edges. Watch the scope of each rule (which operations, read or write, which caller),
   exception lists presented as complete, causes the source does not support,
   caller-visible errors missing or misnamed, and behaviour taken from a name, a comment,
   a declared dependency or code that nothing starts.
3. THEN open the scout's files, compare them with your lists, verify every exclusion
   against its marker, and report the scout's errors separately: for each finding, the
   line of the inventory, the brief or a list that it came from, or "the writer's own".
4. Run <GATE> on your own lists, with the exclusions you verified as their excluded.txt;
   compare the headings and word counts it prints with the plan's tables; run
   <VALIDATOR>. Of errors in other units' files give the count only.
5. Judge as a reader against the owner's words: <QUOTES>. After these pages, could a new
   engineer say what the component is, everything it offers, what it owns and how it
   behaves? Name every top-level concept that is absent or only named, every section that
   lists facts without their mechanism, every detail below the altitude test.

A finding: page and heading, the quoted claim, verdict (wrong / missing / unsupported /
style), evidence `path:line`, the corrected fact ready for the writer. Class: major
(misleads about the component, or omits or only names a top-level concept) / minor / nit.
A page statement that the code contradicts is a finding, also where the code fails its own
evident intent: give what the code does, and list the defect. "The page omits defect X" is
not a finding: list code defects in defects.md beside your report, in the scout's entry
form, "read from code, not reproduced". Say which findings rest on behaviour you did not
read in code.

At a recheck: read every changed passage against source again, your own replacement text
included, not only your findings; say which pages you read again and which not.

End with PASS (no finding), PASS WITH NITS (nits only) or CHANGES REQUIRED (any major or
minor finding), and return a summary: the verdict, the counts by class, what you verified
in full, what you sampled, what you did not read.
```

## Gate template

Run it with bash: `gate.sh <directory of the lists> <page>...`. Set `CODE`
and `PROSE` to the unit's denominators: a list that is named and missing or
without a name fails the gate, so a unit without processes does not name
that list. A list has one name per line and nothing else on the line;
`excluded.txt` must exist, and has the name in its first tab-separated
field. An exclusion removes its name from every list, and the gate does not
check its evidence: the reviewer does. A prose name is matched as a whole
word in the list's spelling, so the list holds the form that the pages use;
a hyphen counts as a word boundary, and a name of several words must stand
on one line. Adapt the patterns to what the standard bans and to the
product's vocabulary: a banned verb that is also a noun of the product
("Run") is taken out of the pattern, and a name that contains a banned word
goes into `EXEMPT`, which silences every line that carries it. The patterns
read fenced text too. The `WORDS` and `H2` lines are printed on every run.

```bash
#!/usr/bin/env bash
# gate.sh <directory of the unit's lists> <page>...      exit status 0 = pass
[ $# -ge 2 ] || { echo "usage: gate.sh <lists directory> <page>..."; exit 2; }
S=$1; shift; F=("$@")
CODE="services operations entry-points modules config-sections"  # in code formatting
PROSE="entities processes"                                       # as words in prose
EXEMPT='$^'   # regex of product names that contain a banned word; $^ matches none
bad=0
for f in "${F[@]}"; do [ -s "$f" ] || { echo "NO PAGE $f"; bad=1; }; done
[ $bad = 0 ] || exit 1
[ -f "$S/excluded.txt" ] || { echo "NO LIST excluded"; bad=1; }
for l in $CODE $PROSE; do
  grep -q '[^[:space:]]' "$S/$l.txt" 2>/dev/null || { echo "NO LIST $l"; bad=1; continue; }
  while IFS= read -r n || [ -n "$n" ]; do
    [ -z "$n" ] && continue
    cut -f1 "$S/excluded.txt" 2>/dev/null | grep -qxF -- "$n" && continue
    case " $CODE " in
      *" $l "*) rg -qF -- "\`$n\`" "${F[@]}" ;;
      *)        rg -qwF -- "$n" "${F[@]}" ;;
    esac || { echo "MISSING $n ($l)"; bad=1; }
  done < "$S/$l.txt"
done
banned() {   # EXEMPT is matched against the line, never against the page's path
  local f x
  for f in "${F[@]}"; do
    while IFS= read -r x; do echo "$f:$x"; bad=1; done \
      < <(rg -n "$@" -- "$f" | rg -v -e "${EXEMPT:-$^}")
  done
}
banned -i -e '\b(suppose|imagine)\b' -e '^consider ' -e 'alone cannot'
banned -e '^(- |\| )?(Use|Check|Verify|Choose|Compare|Keep|Run|Do not) '
banned -i -e '\b(formerly|previously|deprecated|legacy)\b' -e 'no longer' \
          -e 'will be removed'
banned -i -e 'code comment' -e 'the code (states|gives no)' \
          -e 'according to the (code|source|inventory)'
for f in "${F[@]}"; do
  echo "WORDS $f $(awk '/^ *```/{c=!c;next} !c && !/^\|/' "$f" | wc -w)"
  echo "H2 $f: $(awk '/^ *```/{c=!c;next} !c && sub(/^## /,"")' "$f" | paste -sd'|' -)"
done
exit $bad
```

The verb pattern catches advice to the reader, not the mood of a table
column (4.4): that is read, one row of each table.

## Boundaries

- Not for a guide, a tutorial or a runbook, for generated API reference,
  for a README, for comments in code or for the design of a change that is
  not built: their readers and their tests differ.
- A pass, a clean gate and three lenses do not show that no error is left.
  In the source campaign every first unit review required changes, fix
  rounds wrote new errors, readers who then checked every sentence of the
  shared-code pages found major errors that had stood from the start, and
  the last corrections were not confirmed. The component pages never had
  such a reading.
- The procedure is expensive. [one campaign, the content work alone: 170
  agents in 250 runs over three and a half hours, about 58 million tokens
  of fresh input, 1.8 billion read from cache and 8 million written, for
  about 200 pages] It is paid back only where a wrong page costs more. For
  a wiki nobody will act on, write less (16).

Status: v0.1. Distilled from the transcripts, plans, assignments and review
reports of one campaign, through analysts' reports that the author
spot-checked and did not derive again. An earlier state of the scout,
writer and unit reviewer templates was then run once, on one component of
about 6,000 lines: the gate was clean, and the review returned 23 findings,
two of them major. What that run and two cold readings of the text found is
applied here and has not been run again. The fix round, the system pages,
the lenses, the site and the order of 9 have not been run from this text.

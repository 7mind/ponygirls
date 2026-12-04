# Managed single-node ClickHouse provider

Exports: `homeManagerModules.service-clickhouse` and `nixosModules.service-clickhouse`. Both configure
`ponygirls.serviceClickhouse`: one ClickHouse server on loopback and, per key, one database with one restricted user.
It is the store of the ClickHouse storage adapters (`shared/clickhouse-runtime` and what is built on it), as
`ponygirls.servicePostgres` (`nix/postgres`) is the store of the PostgreSQL ones; the two are independent and can run
side by side with the same keys. Applications **consume explicit connections**; no service module enables a server of
its own. Haystack's modules are wired to this provider (`storage = "clickhouse"` with `clickhouse =
connections.KEY`: the root README, "Haystack on ClickHouse"); Manure, Blabber and Chronicle are not yet. The provider
and its database set stay enabled independently of application flags. There is no OCI image (owner decision Q270).

> **Known defect, found 2026-12-02: the keys of one server are not isolated from each other.** A key's user, with
> exactly the five privileges below, can read another key's rows and table names by its own statements. The
> statements that say otherwise in this file ("the user with rights in its own database only", "isolation between
> four keys") describe what the server refuses when it is asked directly, and that is all they establish.
>
> The mechanism: the user may create tables in its own database, and a table's `TTL … DELETE WHERE` condition is
> evaluated by the server's own background merge, with the server's access and not the user's. Observed on
> 26.10.4.207, with users this provider provisioned: `CREATE TABLE every AS merge(REGEXP('.'), '^control$')`, then a
> table whose TTL deletes the rows `WHERE b IN (SELECT body FROM <own database>.every)`, then an insert of guesses:
> within a second the guess that equals another key's value is gone, and the user sees which. The same over
> `system.tables` gives every key's table names, and a prefix match walks a value character by character. With
> `ALTER DELETE` (never granted here) a delete's condition does the same at once.
>
> No grant of this provider closes it: `CREATE TABLE` is what it needs, and the engine asks for that privilege at
> every start. Until the owner's decision on the boundary is built (a server for each service, or a serving user
> without `CREATE TABLE`): **put on one server only services that may read each other's data.** PostgreSQL's
> provider (`nix/postgres`) is not affected.

> **Also open, found 2026-12-03: a key's user can make the server's process open network connections.** With the
> five privileges below, and no grant on any source, statements of a key's own make the server connect to a host,
> port and path of the key's choosing, loopback included, where the same source asked directly is refused for want
> of a grant; the beginning of what is answered comes back to the user. Reproduced on 26.10.4.207 with a user of
> exactly those privileges and a listener on loopback. Files are not reached this way: file forms stay within the
> server's `user_files` directory, and local disks and programs are refused.
>
> So whoever holds a key's password reaches, through the server, what the server's process can reach on the
> network. The closure is being built with the rework of this provider (no remote host allowed in the written
> configuration, the paths for user files emptied, and on NixOS the unit confined to loopback). **Until it lands,
> run this provider only where every holder of a key's password may make connections from the server's host.**

> **Also open, found 2026-12-03: a key's user can read the environment variables of the server's process.** Observed
> on 26.10.4.207 with a user of exactly the five privileges below. So whoever holds a key's password reads whatever
> the server's unit has in its environment, and with it the SHA-256 of the administrator's secret, which `serve`
> puts there ("Accounts"; that secret is 48 random bytes of the provider's making, so its hash alone admits nobody).
> **Keep secrets out of the environment of the server's unit.** The closure comes with the rework of this provider.

```nix
# Home Manager                                             # NixOS
ponygirls.serviceClickhouse = {                            ponygirls.serviceClickhouse = {
  enable = true;                                             enable = true;
  databases.haystack = {                                     databases.haystack.passwordFile = "/run/secrets/haystack-clickhouse";
    passwordFile = "/home/me/.secrets/haystack-clickhouse";  databases.manure = {
    createPassword = true;                                     name = "manure_store"; user = "manure_service";
  };                                                           passwordFile = "/run/secrets/manure-clickhouse";
};                                                           };
                                                           };
```

| Option | Default | Meaning |
|---|---|---|
| `enable` | `false` | the provider |
| `package` | `pkgs.clickhouse` | the server; asserted to be of the 26.10 line ("The version rule") |
| `port` | `18123` | the HTTP interface on `127.0.0.1`, the server's only listener |
| `stateDirectory` | HM `$XDG_STATE_HOME/ponygirls-clickhouse`, NixOS `/var/lib/ponygirls-clickhouse` | the state root ("The state root") |
| `logLevel` | `information` | one of `information`, `warning`, `error`, `fatal` ("What reaches the log") |
| `databases.KEY.name`, `.user` | `KEY` | the database and its user: `[a-z_][a-z0-9_]{0,62}`, distinct, not `default`, `system`, `information_schema`, `ponygirls_provider` |
| `databases.KEY.passwordFile` | none | a private runtime file with the user's password, outside the store |
| `databases.KEY.createPassword` | `false` | permission to create a missing password file; an existing one is never replaced |

Read-only, for the services' modules: `connections.KEY = { url; database; user; passwordFile; readinessUnit; }`, the
fields of `ponygirls.clickhouse.Endpoint` and of a service's `clickhouse` configuration block, and the unit after which
the database exists and its user signs in with that file; and `manifestFile`, the provider's nonsecret manifest.
`connections.haystack` of the examples: `url = "http://127.0.0.1:18123"`, `database = "haystack"`, `user = "haystack"`,
`passwordFile` as given, `readinessUnit = "ponygirls-clickhouse-database-haystack.service"`.

What PostgreSQL's options have and these do not: schemas and extensions (the engine creates its own tables), limits
on connections and statement, lock and idle timeouts, and memory per statement. Here each of them would be a setting or
a constraint of a profile, or a quota, which the engine must not find ("What the server sets"); the engine bounds its
own statements. To bound the server's memory, bound its unit (`MemoryMax=` on `ponygirls-clickhouse.service`): a
`max_server_memory_usage` below what the unit's control group already holds makes the server refuse every statement
(seen while this was written: code 241 on each).

## What it guarantees

- **One node, one listener.** The server listens on `127.0.0.1:<port>`, HTTP, and on nothing else: no native protocol,
  no MySQL or PostgreSQL wire, no interserver port, no Keeper, no cluster. A replicated table cannot be created.
- **No account without a secret.** The only accounts are the provider's administrator and the keys' users. The stock
  server's passwordless `default` user does not exist: a request that names no user, or `default` with any password or
  none, is answered 401 (code 194), a known user with a wrong or missing password 403 (code 516). The server refuses to
  create an account without a password, or with one stored in clear (`allow_no_password`, `allow_implicit_no_password`,
  `allow_plaintext_password` are 0).
- **A database and a user per key**, the user with rights in its own database only ("The restricted user"). That
  is what the server refuses when asked directly; it is **not** isolation between keys (the note at the head).
- **Nothing between the engine and its statements.** The default profile is empty; no setting, constraint, quota,
  row policy or role is bound to a key's user or database. Provisioning verifies this each time and fails if it finds
  one; it does not remove what somebody else added. It looks twice: as the administrator, at what is bound to the
  user from the user's side and from a profile's (`CREATE SETTINGS PROFILE … TO` the user or `TO ALL`), at quotas,
  roles and row policies; and as the user itself, at its own view of its settings, where none may be changed and none
  constrained, by whatever way one reached it.
- **A password is created once and never rotated** ("Passwords").
- **A state root is this provider's or it is refused** ("The state root").
- **Readiness.** `ponygirls-clickhouse-database-KEY.service` is active only after the server answered, the database
  and the user exist as above, and a sign-in with the key's password file succeeded. It is stopped with the server:
  by a stop or a restart of the server, and when the server's process dies ("Lifecycle").

What it does not:

- **No replication, no backup.** One process on one directory ("Backup").
- **No isolation of load.** Keys share the server's memory, threads and disk; no quota or limit separates them, since
  those are what the engine must not find. A key's user may send any setting with its own statements.
- **No confidentiality on the wire.** HTTP on loopback carries each password in a header of each request. Every local
  account can connect to the port and try a password; a process that holds the port while the server is down would be
  sent the passwords of whoever connects (a service's engine; this provider's provisioning sends none until the
  server's unauthenticated `/ping` answers, and under systemd starts only after the server reported itself ready).
- **No removal.** A key taken out of the configuration keeps its database and its user, who still signs in; drop them
  by hand as the administrator. Nothing is deleted or rotated automatically.
- **Home Manager: no isolation between services.** All units share one Unix account; a user's privileges in ClickHouse
  do not keep its password file from a process of the same account. Use NixOS's separate users for that boundary.

## What the server sets

The written configuration (`policy.nix`, `settings`) is one file and the whole of what the server reads: nothing of the
package's sample configuration is merged in, so a listener, an account, a profile or a log table exists only if it is
in this table. Every entry is a setting of the server; **none is a setting of statements**: the default profile is
empty, so every statement runs under the server's defaults and what the statement itself sends. That is why none can
conflict with what the engine sends (`shared/clickhouse-runtime/README.md`, "Settings it relies on"): the engine's
settings travel with each statement and there is no profile value for them to differ from; `shared-clickhouse` asks
`system.settings` as each key's user and finds no setting changed and none constrained.

| Entry | Value | Why |
|---|---|---|
| `listen_host`, `http_port` | `127.0.0.1`, `port` | the one listener: the interface the engine and this provider speak. No other port is written, so none is opened; the provider needs none (it provisions over the same interface) |
| `path` | `<state root>/data/` | everything the server stores: tables, metadata, its temporary and user-file directories, the processed configuration |
| `access_control_path` | `<state root>/data/access/` | where users and grants made by statements are kept: the keys' users, each as a salted hash |
| `timezone` | `UTC` | the server's clock zone does not depend on the host (`/etc/localtime` is absent in a sandbox and on a NixOS without a zone). The engine sends and reads instants as epoch numbers, never as local time |
| `umask` | `077` | the server would otherwise create its files group-readable (027) inside the private root |
| `core_dump.size_limit` | `0` | a crash writes no memory image: the server's memory holds the passwords of requests under way |
| `send_crash_reports.enabled` | `false` | nothing leaves the host |
| `logger.level`, `logger.console` | `logLevel`, `1` | the log goes to the unit's standard error, that is the journal; no log file |
| `logger.levels` | four loggers at `none` | "What reaches the log" |
| `allow_no_password`, `allow_implicit_no_password`, `allow_plaintext_password` | `0` | the server itself refuses an account without a hashed secret, whoever asks for it |
| `access_control_improvements.select_from_system_db_requires_grant`, `.select_from_information_schema_requires_grant` | `true` | a key's user reads no system table that tells of others (users, grants, processes, parts, server settings) |
| `access_control_improvements.table_engines_require_grant` | `true` | a key's user creates tables of the engines it was granted and of no other |
| `access_control_improvements.users_without_row_policies_can_read_rows` | `true` | were a row policy ever written for another user, a key's user would still read every row: with the server's default it would read none, which the engine would take for an empty state. Provisioning refuses a row policy on a key's database in any case |
| `profiles.default` | empty | the profile every user has must exist; it holds no setting and no constraint |
| `users.ponygirls_provider` | hash from the environment, `127.0.0.1`, profile `default`, `access_management` | the administrator ("Accounts") |

Not written, and therefore absent: `tcp_port`, `mysql_port`, `postgresql_port`, `interserver_http_port`, `grpc_port`,
`prometheus`; `remote_servers`, `zookeeper`, `keeper_server`; `query_log`, `text_log` and the other log tables (no
table keeps a statement); `quotas`; a `default` user; `dictionaries_config`, `user_directories`; TLS. What the server
does by default and this configuration leaves alone: its request handlers (the interface also answers, without
credentials, `/ping`, `/replicas_status` and the built-in static pages `/play`, `/dashboard`, `/merges`, `/binary`,
`/jemalloc`, none of which reads the store), its memory bound (0.9 of the memory it finds), its caches and thread
pools.

## The server's clock

**The clock of a host that runs this server is slewed and never stepped while the server runs.** Its time service
corrects the clock by changing its rate (chrony's default, without a `makestep` that applies after the start;
ntpd's `-x`; no `systemd-timesyncd`, which steps beyond 0.4 s), a leap second is smeared, and nobody sets the time by
hand on a running host. A correction that needs a step is made with the server stopped. Nothing in this module
configures a time service: the rule is the operator's, as the host's is.

Why. The storage engine reads one clock, the server's, and bounds by it how long a snapshot may be read, how long a
block may still land, how long a lease lasts and how old a stage may be recorded
(`shared/clickhouse-runtime/README.md`, "The server's clock"). What the engine does itself: every read that the store
answers checks the recorded floor of collection, so a reader whose snapshot collection has passed is refused
whatever the clock says; and an engine that reads a stamp of this server more than a tenth of a second earlier
than one it read before raises its fault, which fails its later units until its service has stopped and started
again (a unit that was open goes on to its end). What still depends on the rule: where a block lands, and with it
what a reader at or above the floor is answered, until the server checks the head at every commit (the same
decision of the owner, Q317; not built in the engine yet); and, as bounds on resources only, a
snapshot's deadline, a stage's age and a lease's length. A step that no engine sees (while no service reads, or
forward) is not noticed by anything.

## Accounts

**The administrator**, `ponygirls_provider`, is defined in the written configuration, reachable from `127.0.0.1` only,
by a secret that `init` creates in the state root (`admin-password`, mode 0600). The configuration holds no secret: it
names an environment variable, and `serve` puts the secret's SHA-256 there before it becomes the server. Whoever owns
the state root administers the server, as with PostgreSQL's peer-authenticated owner. Nothing in the data refers to
this secret: a lost file is replaced by a new secret at the next start.

**Passwords.** A key's password is one line of visible ASCII (`!` to `~`, at most 4096 bytes): it travels in an HTTP
header, which carries nothing else reliably (the JDK's client sends other characters as Latin-1 or refuses them).
Another file is refused before anything is made. With `createPassword` a missing file is created (64 characters from
48 random bytes, mode 0600, written whole and then named, replacing nothing); an existing file is read and never
written. The server gets `SHA-256(password ‖ salt)` and the salt in the statement that creates the user, never the
password. An existing user keeps its hash: no statement of the provider changes one. After every provisioning the
provider signs in as the user with the file; a file that does not match **fails** the unit
(`runtime authentication failed; existing user password was NOT rotated`) and no stored hash is changed. To change a
password, an operator alters the user as the administrator and replaces the file.

Password files follow `nix/postgres`: a managed symlink (agenix) is followed and its target checked; a file readable by
group or others, a FIFO, a directory or a device is refused, each without blocking. On NixOS a key without
`createPassword` gets its file through `LoadCredential`, read by the same strict reader as the PostgreSQL provider's
(the unit's credential directory, root-owned ancestors, exactly systemd's access list for the provider's own user),
bound to `/run/credentials/ponygirls-clickhouse-database-KEY.service/database-password`. A key with `createPassword`
has its file created by that unit, as the user `ponygirls-clickhouse`: the directory must be that user's to write, and
a service of another user reads the file through its own `LoadCredential`.

## The restricted user

`provision` leaves a key's user with exactly these privileges, replacing whatever it held (one statement, `GRANT … WITH
REPLACE OPTION`), from this host only (`HOST LOCAL`):

| Privilege | Statement of the engine that the server refuses without it (code 497) |
|---|---|
| `CREATE TABLE ON <database>.*` | `CREATE TABLE IF NOT EXISTS incarnation…`, the first statement of `createTables`, also when the table exists: `ClickHouseStorage.migrate` fails `store-unavailable` |
| `INSERT ON <database>.*` | `INSERT INTO incarnation` (a writer's registration), then every commit and every staged `INSERT` |
| `SELECT ON <database>.*` | the opening read of every unit (`SELECT … FROM control`); and the commit `INSERT` itself, whose constraint `registered` reads `incarnation` through `joinGet` (`SELECT(session, ok) ON <database>.incarnation`): reading `control` alone commits nothing |
| `TABLE ENGINE ON Join` | `CREATE TABLE incarnation … ENGINE = Join` |
| `TABLE ENGINE ON MergeTree` | `CREATE TABLE control … ENGINE = MergeTree`, and every staged table |

Found by running, not by reading: `shared-clickhouse` revokes each in turn and sends the statement; the provisioned
lane (`haystack-clickhouse-provisioned-jvm`) runs the engine and Haystack's storage with all five and nothing else.
Not needed, and not granted: `CREATE TEMPORARY TABLE` (a unit's own rows travel as external data, which needs none),
`ALTER`, `DROP`, `TRUNCATE`, `OPTIMIZE` (the engine removes and changes nothing in place), `SHOW` (implied for what a
user may read), any source (`FILE`, `URL`, `REMOTE`, …), and everything of access management.

What the user cannot do (each refused with code 497 in `shared-clickhouse`): read, write or create anything in another
key's database, or use a table of it through `joinGet`; drop, truncate, alter, optimise or rename its own tables;
create a database, a user, a role, a quota, a row policy, a settings profile, a function or a dictionary; grant
anything; alter itself; create a table of another engine (`Memory`, `Log`, `URL`, `File`, a temporary one); read a
file, a URL or another server; read `system.users`, `grants`, `processes`, `parts`, `server_settings` or
`information_schema`; `SYSTEM` commands, `BACKUP`, `KILL QUERY`. It sees one database, its own.

What it can do beyond what the engine needs, by the privileges above: create a view over its own tables (`CREATE VIEW`
goes with `CREATE TABLE`), call functions that reach nothing (`numbers`, `values`, `format`), and send any setting
with its own statements.

## The state root

```
<stateDirectory>/            0700, the owner's
  ponygirls-provider-v1      the marker: "clickhouse-26.10"
  admin-password             the administrator's secret
  data/                      the server's `path`
```

`init` (the first step of `serve`) marks a new root before anything else is written to it. It refuses, and writes
nothing: a root with `data/` and no marker (`refusing adoption of an unmarked state root`: a server's directory this
provider did not start, or a lost marker); a marker with another text (`unknown state root ownership marker`: the
PostgreSQL provider's root, or another version line's); a root that is a symlink or open to group or others. No server
starts on a refused root, and its unit fails for good: what the provider's script refuses is not tried again
(`RestartPreventExitStatus=1`), while a start attempt that failed otherwise is tried again after 5 s and a server that
died is started again ("Lifecycle" says when at once and when after that pause).

**The version rule.** The server is of the 26.10 line (`26.10.x`): the line on which the engine's settings were examined
one by one (the design's experiment 21). The options assert it, the provider's script refuses another line, and
provisioning refuses a server that answers with another version. A root is run by the line that marked it. Moving to
another line is a change of this provider, not of an option: the engine's examination is run again on the new server,
the assertion and the marker rule are changed with it, and only then is it decided whether a root of the old line is
taken over in place (ClickHouse reads an older server's directory; it does not go back) or loaded anew.

**Moving a state root.** Stop `ponygirls-clickhouse.service`, move or copy the whole directory with its ownership and
modes, set `stateDirectory`, start. The configuration's paths follow the option and nothing inside the root names its
own place (`shared-clickhouse` copies a stopped root and serves from the copy, at another path and port).

## Backup

None exists yet: no tool, no schedule, no restore procedure. What an operator can rely on today is a **cold copy**:
stop `ponygirls-clickhouse.service` (the units that require it stop with it), copy the whole state root with ownership
and modes, then start what was stopped with it: each consuming service's unit (Haystack: `haystack.service`, under
Home Manager `<prefix>-haystack.service`), which starts its key's unit and the server through `Requires`. Starting
`ponygirls-clickhouse.service` alone is not enough: it brings back no key's unit and no consumer ("Lifecycle"). The
copy is a complete store, as above; the passwords' files are the operator's own to keep. A copy
taken while the server runs is not a backup, and the server's own `BACKUP` to a file or a disk is refused: this
configuration names no place for one (`backups.allowed_path`, `backups.allowed_disk`).

## Lifecycle

- Home Manager: `ponygirls-clickhouse.service` and `ponygirls-clickhouse-database-KEY.service`, user units.
- NixOS: the same two, system units under the system user `ponygirls-clickhouse`, which owns the state root.
- The server's unit is `Type=notify`: it is active when the server listens, so a database unit (`Requires`, `After`)
  starts against a server that answers; `provision` still waits up to 60 s for it, as when it is run by hand.
- **A start attempt of the server that fails** (its port held by another process, a server that dies while it loads)
  is tried again after 5 s, and the unit does not pass through `failed` on the way (`RestartMode=direct`): the start
  jobs of the keys' units and of what requires them, queued at boot, at a switch or by a start, stay queued through
  the failed attempts and run when one succeeds. Every key's readiness unit and its consumers then come up without
  an operator. (With systemd's default the first failed attempt ends those jobs with the result `dependency`, and the
  attempt that succeeds starts the server alone; a systemd older than 254 does not know the setting and behaves so.)
  What the provider's script refuses is not tried again: the unit fails and the queued jobs end with it.
- **A server that dies** (a crash, a kill, out of memory) is started again by systemd, and what requires it
  is restarted with it. `RestartMode=direct` alone would not do that: it restarts the server by itself and leaves the
  keys' units active over the outage. So when the server's process has ended, the unit's `ExecStopPost` asks for a
  restart of every key's unit that is up or starting (`systemctl try-restart` by the units' name pattern; what requires
  a key follows by its `Requires`). They are stopped at once: no readiness unit is active, and no consumer runs, while
  the server is away. They start again in order once the server answers: each key is provisioned and signed in
  anew, then what requires it starts. If the next start attempt fails as well, their start jobs wait as above. A unit
  that was down, by hand or after a stop of the server, stays down.
- **When it is started again.** While a key's unit is up or starting, **at once**: that unit's restart holds a start
  job for the server (its `Requires`), which systemd runs as soon as the units that require the server have stopped,
  without the pause of `RestartSec` (its log: `Scheduled restart job immediately on client request`). And whatever the
  end was: an end that systemd counts as clean (the process exits with 0, or is sent SIGTERM itself) is followed by a
  start too, though `Restart=on-failure` alone would start nothing after it. **Only a stop of the unit**
  (`systemctl stop ponygirls-clickhouse.service`, a shutdown) **ends the server without a start following**: it stops
  the keys' units first, so that none is up when the process ends. The pause of 5 s is kept in two cases: before a
  start attempt that follows a failed one, and after a death while no key's unit is up or starting, where only
  `Restart=on-failure` acts (a clean end is then followed by no start).
- **A server that keeps dying** right after it became ready is therefore started again round after round without a
  pause, and each round restarts the keys' units and their consumers. The unit's start limit ends that, and is set
  here, not inherited: `StartLimitIntervalSec=60`, `StartLimitBurst=20`. A start at once costs two start requests (the
  key's restart asks for the start while the unit waits for its own restart, and the hurried restart asks again), so
  the limit is ten such rounds within a minute: the next request is refused. **What an operator then sees**:
  `ponygirls-clickhouse.service` is `failed` with the result `start-limit-hit` (its log: `Start request repeated too
  quickly`), the start jobs of the keys' units and of their consumers have ended with the result `dependency`, those
  units are down, and nothing is tried again by itself. **What to do**: read the cause of the deaths in the unit's
  log (`journalctl -u ponygirls-clickhouse.service`: the server's own last lines before each `Main process exited`),
  remove it, then `systemctl reset-failed ponygirls-clickhouse.service` (a start before that, or before the minute
  has passed, is refused again) and start what was running: a consumer or a key's unit, which starts the server by its
  `Requires` (the server started alone brings no key back).
  The keys' units have no start limit of their own (`StartLimitIntervalSec=0`): they are restarted with every round,
  and systemd's default for them (5 starts in 10 s) ended the key's unit first, at the sixth round of a loop of
  rounds under 2 s, with the server left running (seen in the check before the setting was made).
  Why these numbers: the retry of a start attempt that fails makes one request in 5 s, at most 13 in a minute, and
  must never be ended, since its cause may pass ("What waits meanwhile"); 20 leaves room beside it for a death that
  came first and for an operator's own restarts. systemd's default, 5 requests in 10 s, is by the same count a server
  ended for good at its third death in ten seconds (counted, not run). What the limit does not end: rounds of 6 s or more (a server that needs that
  long to load before it dies), which never make 21 requests in a minute, and deaths that come before the key's unit
  starts, each followed by the pause like a failed start attempt. Both go on, at most ten and twelve starts a minute,
  until the cause is removed or the unit is stopped.
- **What waits meanwhile.** While the start attempts keep failing for a cause that does not pass (the port taken by
  another service, a store the server cannot load), the server's start job does not end, and whatever waits for it
  or for a job queued behind it waits too: a `systemctl start` without `--no-block`, a configuration switch that
  started them, and at boot the target that wants them (`multi-user.target`; Home Manager: `default.target`). The way
  out is the cause, which the unit's log names at each attempt, or `systemctl stop ponygirls-clickhouse.service`,
  which ends the attempts and the waiting jobs. (The checks queue their starts with `--no-block`; the blocking
  callers follow from how systemd waits for jobs and were not run.)
- The server's unit names no database and a key's unit names that key only: adding, changing or removing a key
  changes neither the server's unit nor another key's, and no application package is an input of either.
- A service's own migration unit is ordered after its key's readiness unit, as with PostgreSQL. A restart of the
  server, by an operator or by systemd after a death, is a restart for every key that is up and for what requires it;
  the engine registers anew with the new incarnation (its `registered` constraint).

**NixOS: a unit of its own, not `services.clickhouse`.** NixOS's module copies the package's sample configuration
(five listeners, the passwordless administrator `default` open to every address the server listens on, sample
clusters, log tables) and offers only files merged over it. Closing that would be a list of removals to keep in step
with each release's sample file, and the server would run a configuration that no check of this repository ran. Here
the written configuration is the whole configuration, the same file under Home Manager, under NixOS and in the checks.
The two do not touch: another unit, another user, another state root, another port; a host can run both.
The unit runs with `ProtectSystem=strict` and the state root as its only writable path.

## What reaches the log

The server writes to its unit's log at `logLevel`. Four loggers are off: `executeQuery`, `DynamicQueryHandler`,
`AsynchronousInsertQueue` and the parallel parser's own. Through them a failed statement reached the log with its text
and with the values its error quotes (a value that does not parse, a parameter, a row, the columns of a violated
constraint). `shared-clickhouse` sends such statements with seven canaries, one in a body cut short, and finds none
of them in the log. This is a list of loggers seen to do it on 26.10.4.207, not a property of the server: treat the
log as possibly holding fragments of statements. A failed sign-in is logged with the user's name and without a
password. The levels `debug` and `trace` are not offered: they log request addresses, which carry parameters.
The provider's script prints one line on failure, a fixed reason without a value, and exits 1.

## Checks

- `shared-clickhouse`: the provider's script with the written configuration and the manifest of `policy.nix`, on
  servers the build owns: the state root's marks and refusals, the one listener, requests without a secret, what the
  server sets, provisioning and its repetition, the privileges one by one, isolation between four keys, passwords,
  the log, stop, kill and restart, a copied root; and the password-file and loaded-credential contracts.
- `haystack-clickhouse-provisioned-jvm` (`haystack/scripts/test-clickhouse-provisioned.sh`): the engine and Haystack's
  storage as a key's user, on a server the provider's script started and provisioned.
- `shared-clickhouse-modules`: both adapters as they evaluate, alone and beside the services' modules and the
  PostgreSQL provider; imported and not enabled they render what was rendered without them.
- `clickhouse-unit-restart-policy-vm`: what follows an end of the server's process by the NixOS unit's declared policy,
  under real systemd with a stand-in for the server (a process that reports readiness and then stays, ends as it is
  told, or dies whenever its key is being provisioned): a start at once after a kill and after a clean end while a
  key's unit is up, the pause and no start when none is, no start after a stop, failing start attempts that the start
  limit does not end, a server that keeps dying ended by it after ten rounds, and the recovery by `reset-failed`.
- `haystack-clickhouse-vm`: a real consumer. Haystack's NixOS module with `storage = "clickhouse"` on this provider,
  the native server and the real ClickHouse server in one VM: the units' order at boot, the API with a token, a
  server that does not answer for a while, its unit's restart and its kill, and a boot whose first start attempt of
  the server fails.
- `haystack-migrate-store-vm`: the cut-over of a deployment from the managed PostgreSQL to this provider through
  Haystack's NixOS module (`haystack/server/README.md`, "Through the Nix modules"): the key added by an activation
  beside a serving PostgreSQL deployment, the migration's unit as the key's restricted user, and the server on the
  key afterwards; then the way back, after which the key's database is a store that was left and takes no server
  until it is emptied.
- `clickhouse-unit-graph-vm`, `hm-clickhouse-unit-graph-vm`: the exported modules' units under real systemd in an owned
  VM, system and user, with explicitly synthetic consumers (the provider's own lifecycle, apart from any service): boot, the
  loaded credential read in its actual unit (NixOS), a consumer's restart, the server's restart, its kill and automatic
  restart, manual stop and start, a replaced password (NixOS), a key added and taken out by a configuration switch
  without a restart of anything else, a state root without its marker.

All are members of `verify-all`, beside the PostgreSQL provider's; the provisioned lane and the cut-over are also
members of `verify-haystack`.

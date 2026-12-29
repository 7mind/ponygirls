package chronicle

import cats.effect.IO
import java.sql.{Connection,SQLException}
import scala.concurrent.duration.FiniteDuration
import scala.util.Using
import ponygirls.auth.{AccountEffects,AccountFailure,AccountSql,ImperativeAccountSql,IndexingPreferenceSql,ManagedToken}
import ponygirls.retrieval.postgres.ManifestAnnIndex

/** [[ArchiveLifecycle]] on PostgreSQL: the start that migrates `db` and reconciles it with a declaration, the reseed and
  * the diagnostics. `config` is the deployment's, for what the declaration does not carry and only this backend builds
  * (the vector index of the configured dimensions); `startupCandidateIndexBytes` is the largest heap a start builds the
  * candidate index on; `startupWordRows` and `startupWordHeads` are the most search rows and sources of an archive whose
  * word lists a start builds itself; `startupEmbeddingPartIndexBytes` is the largest heap of accepted work a start
  * builds the index of the embedding parts on; `startupSearchIndexBytes` is the largest table of search rows a start
  * builds the vector index of the configured dimensions on; `startupPlaceIndexBytes` is the largest heap of word lists
  * a start builds the index of a list's place on; `startupProjectIndexBytes` is the largest table of revisions' rows
  * a start builds the index of the rows that are not marked superseded on. `identity` is the embedding identity the
  * process is built under, and `told` receives what the start settled about it with the ledger of adopted manifests
  * (below).
  *
  * How the port's guarantees are kept here. The first phase and the last are one transaction each; the middle one, the
  * backfill, is a transaction that checks and can refuse the start, then one committed transaction for each batch of
  * revisions. The first phase and the last take the start lock first (`pg_advisory_xact_lock(71393721)`, as the
  * reseed does): a second process's such unit waits for the lock, and it is released at the unit's commit, so the lock
  * never spans the start. Each batch of the backfill takes a lock of its own (`archive-projection-backfill`); nothing
  * but the table locks of their statements orders a batch and another process's first phase. A statement that waits
  * longer than the pool's lock timeout fails its transaction, which then leaves nothing. Every statement of the
  * migrations is written to be run again.
  *
  * The first phase also creates the tables of the shared account library (`ponygirls_account_*`, AccountSql.initialize)
  * before those of the imperative accounts, as the other services' migrations do, and moves the browser sessions and
  * the tokens into them (migrations 034 and 035; docs/drafts/20261201-1843-chronicle-accounts-on-shared-library.md, 4.1
  * and 4.2): from then on the sessions are rows of `ponygirls_account_sessions`, the tokens, issued and configured,
  * rows of `ponygirls_account_tokens`, the fingerprints of the declared directory rows of `ponygirls_account_users`,
  * and the library's installation reconciles all three with the declaration, with Chronicle's projection (`ch_users`)
  * written inside it. An earlier release cannot start on a database whose sessions or tokens have moved until
  * chronicle/scripts/down-035-shared-tokens.sql and then chronicle/scripts/down-034-shared-sessions.sql have run.
  *
  * The first phase also makes the objects of the word lists (migration 036; the word-search specification
  * docs/drafts/20261204-2000-chronicle-word-search-spec.md, R25 to R29) and, on an archive within `startupWordRows` and
  * `startupWordHeads`, the lists and their index; a larger archive whose lists are not built refuses the start with the
  * operator's script (`wordLists`). An earlier release serves unchanged on a database that has them.
  *
  * The first phase also makes the index of a list's place (migration 042, `placeIndex`) on a table of lists within
  * `startupPlaceIndexBytes`, and leaves its expression without planner statistics: where it finds the index with
  * another statistics target, or with statistics that an `ANALYZE` stored, it sets the target and removes the
  * statistics, and `report` receives a line for each once the whole start succeeded, as it receives the start's
  * other progress lines. An earlier release serves unchanged on a database that has the index.
  *
  * The first phase also makes the flag of a superseded revision and the index of the revisions' rows that are not
  * marked (migration 045, `projectIndex`), each where the catalog lacks it, the index on a table within
  * `startupProjectIndexBytes` ([[requireProjectIndex]]). It marks no row. An earlier release serves unchanged on a
  * database that has both: its statements name neither.
  *
  * The first phase runs at READ COMMITTED, which it sets itself before it takes the start lock: what it reads after the
  * lock is what the starts before it committed, under any default level of the database or the role.
  *
  * The first phase also keeps the ledger of adopted manifests (migration 037, [[EmbeddingLedger]]): before the
  * declaration's profiles are registered it records the decision `identity` carries ([[EmbeddingLedger.record]]): an
  * adoption is written, a kept and an unverified manifest write nothing. The ledger must still hold the adoption the
  * decision was made on: a start that finds another one, because another process's start adopted meanwhile, fails,
  * `conflict`, and leaves nothing; the start made again decides on what it finds. `told` receives the lines of the
  * decision after the whole start succeeded, as `report` receives its own; an adoption that leaves owners on a
  * profile of another embedding space says so in a second line. An earlier release ignores the table.
  *
  * The first phase also makes the three tables of the models' readings (migration 041, [[ModelMeasurements]]): tables
  * without a foreign key, which no start reads or writes. An earlier release ignores them. And the first phase reads
  * the adoption of the ledger that the start is bound under ([[EmbeddingLedger.bound]]), which [[adopted]] answers
  * once the whole start has succeeded.
  *
  * The first phase also retargets ([[EmbeddingSpaceChange.retarget]];
  * docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, section 3): once the declaration's profiles
  * are registered and every user has a target, the owners whose target is a profile of the preferred profile's
  * policy and descriptor on another embedding space are moved to the preferred profile, with their jobs, at every
  * start and whatever the start decided of its manifest. It is in this transaction and in no other, so the adoption,
  * the profile, the moved targets, the ended and the new jobs, the runs they continue and the record of the
  * retargeting exist together or not at all: a start that fails here leaves all of them as they were, and the start
  * made again decides anew and retargets; a start that fails in a later phase leaves the retargeting done. The
  * owners that the second line of an adoption counts ([[EmbeddingLedger.Settled]]) are those the retargeting does
  * not move: of another policy or descriptor, or on a profile that is not registered. `told` also receives, after the lines of the decision, one line for the
  * latest record of a retargeting that the database holds (ch_embedding_space_changes, migration 040), whether this
  * start retargeted or an earlier one did, and none on a database without a record: so the line of a start that
  * retargeted and then failed in a later phase is told by the next start that succeeds.
  *
  * The first phase also acts by the form of the configured embedding space's stored vectors ([[StoredVector]];
  * docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R1, SV.R21 as its section 17 amends it). It reads
  * the form once it has the start lock, before its first migration ([[configuredForm]]): the form of the space's row,
  * or the one in which this start will register a space that has none. For a space of the form `piece` everything is
  * as before: the gate of the vector index over the search rows and that index. For one of the form `text` the start
  * asks for no index over the search rows and builds none; once the space is registered it makes the space's own two
  * tables with their indexes and the trigger where the catalog has none of them and the space had no row
  * before this start (the specification's amendment A15), finds them where it has all, and is
  * refused in any other state ([[StoredVector.Text.establish]]). The space's row is read again after the
  * registration: a start that finds another form there than it decided on fails, `internal`, and leaves nothing.
  * Migration 044 makes what a space of either form needs of the schema; a database on which no space is of the form
  * `text` is one that the release before this migration serves. */
final class PostgresLifecycle(db: Database,config: Config,identity: EmbeddingResolution,told: String => Unit,startupCandidateIndexBytes: Long,startupWordRows: Int,startupWordHeads: Int,startupEmbeddingPartIndexBytes: Long,startupSearchIndexBytes: Long,startupPlaceIndexBytes: Long,startupProjectIndexBytes: Long) extends ArchiveLifecycle {
  def this(db: Database,config: Config,identity: EmbeddingResolution,told: String => Unit,startupCandidateIndexBytes: Long,startupWordRows: Int,startupWordHeads: Int,startupEmbeddingPartIndexBytes: Long,startupSearchIndexBytes: Long,startupPlaceIndexBytes: Long) =
    this(db,config,identity,told,startupCandidateIndexBytes,startupWordRows,startupWordHeads,startupEmbeddingPartIndexBytes,startupSearchIndexBytes,startupPlaceIndexBytes,Database.startupProjectIndexBytes)
  def this(db: Database,config: Config,identity: EmbeddingResolution,told: String => Unit,startupCandidateIndexBytes: Long,startupWordRows: Int,startupWordHeads: Int,startupEmbeddingPartIndexBytes: Long,startupSearchIndexBytes: Long) =
    this(db,config,identity,told,startupCandidateIndexBytes,startupWordRows,startupWordHeads,startupEmbeddingPartIndexBytes,startupSearchIndexBytes,Database.startupPlaceIndexBytes)
  def this(db: Database,config: Config,identity: EmbeddingResolution,told: String => Unit,startupCandidateIndexBytes: Long,startupWordRows: Int,startupWordHeads: Int,startupEmbeddingPartIndexBytes: Long) =
    this(db,config,identity,told,startupCandidateIndexBytes,startupWordRows,startupWordHeads,startupEmbeddingPartIndexBytes,Database.startupSearchIndexBytes)
  def this(db: Database,config: Config,identity: EmbeddingResolution,told: String => Unit,startupCandidateIndexBytes: Long,startupWordRows: Int,startupWordHeads: Int) =
    this(db,config,identity,told,startupCandidateIndexBytes,startupWordRows,startupWordHeads,Database.startupEmbeddingPartIndexBytes)
  def this(db: Database,config: Config,identity: EmbeddingResolution,told: String => Unit,startupCandidateIndexBytes: Long) = this(db,config,identity,told,startupCandidateIndexBytes,Database.startupWordRows,Database.startupWordHeads)
  def this(db: Database,config: Config,identity: EmbeddingResolution,told: String => Unit) = this(db,config,identity,told,Database.startupCandidateIndexBytes)
  private val handed=new java.util.concurrent.atomic.AtomicReference(Option.empty[ponygirls.retrieval.AdoptedManifest])
  /** The adoption of the ledger that this process is bound under, as the last start of this object that succeeded
    * read it in its first transaction; none before such a start, and none of a start that failed. The readings of
    * the process's models are written and answered under its key ([[ServingModels]]). */
  def adopted: Option[ponygirls.retrieval.AdoptedManifest] = handed.get
  private def migrate(c: Connection,name: String): Unit = {
    val stream=getClass.getResourceAsStream(s"/$name")
    Check(stream!=null,"config","missing migration resource")
    val sql=Using.resource(scala.io.Source.fromInputStream(stream))(_.mkString)
    Using.resource(c.createStatement())(_.execute(sql))
  }
  /** Model identity v1 is retired: rows that migration 021 would discard refuse the start instead. */
  private def requireRetiredModelIdentityMigrated(c: Connection): Unit = {
    List("ch_retained_profile_reads","ch_checkpoint_namespaces","ch_model_identity_migrations").foreach { table =>
      val remaining=Sql.one(c,"SELECT to_regclass(?) IS NOT NULL",table)(_.getBoolean(1)).contains(true) && Sql.one(c,s"SELECT 1 FROM $table LIMIT 1")(_ => true).nonEmpty
      Check(!remaining,"migration-required",s"model identity v1 rows remain in $table; migrate them with the legacy-retirement procedure before starting this release")
    }
    // The singleton only seeded the owner targets of users that had none (an archive from before owner targets).
    val unseeded=Sql.one(c,"SELECT to_regclass('ch_profile') IS NOT NULL AND EXISTS(SELECT 1 FROM ch_users u WHERE NOT EXISTS(SELECT 1 FROM ch_owner_targets t WHERE t.owner=u.id))")(_.getBoolean(1)).contains(true)
    Check(!unseeded,"migration-required","users without an owner target in an archive from before owner targets; start the previous release once to seed them, then migrate with the legacy-retirement procedure")
  }
  /** The old publication formats are retired: until migration 022 has added its check, a generation that is not retired
    * and not in a current format (including one without a format) refuses the start instead of failing the check. */
  private def requireRetiredPassageFormatsMigrated(c: Connection): Unit = {
    val checked=Sql.one(c,"SELECT 1 FROM pg_constraint WHERE conrelid='ch_generations'::regclass AND conname='ch_generations_current_format_check'")(_ => true).nonEmpty
    val remaining= !checked && Sql.one(c,s"SELECT 1 FROM ch_generations WHERE NOT retired AND (passage_format IS NULL OR passage_format NOT IN ${GenerationRows.formatsSql}) LIMIT 1")(_ => true).nonEmpty
    Check(!remaining,"migration-required","generations that are not retired remain in an old publication format; retire them with the legacy-retirement procedure before starting this release")
  }
  /** The stored forms of the registered embedding spaces. The form in which a space's vectors are stored is recorded
    * in the space's row, in the column `vector_form` of ch_embedding_spaces, which migration 044 makes
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R1), and a release serves a space only in a
    * form that it knows: of another form it has neither the tables nor the statements. The release before that
    * migration, on a database where a space of the form `text` is registered, would, as that specification reads
    * its code (SV.R23, read and not observed), answer semantic searches from the vectors of its own form alone,
    * with no failure, and write vectors that nothing refers to. So a start refuses a database in which a space is
    * registered whose row names a form outside [[StoredVector.forms]], whatever the name, or names none (a NULL,
    * which the column as the migration makes it excludes and a release that this one knows nothing of may allow):
    * it accepts exactly the forms that this release knows, `piece` and `text`, and the gate stays for a form of a
    * later release (the specification's section 17, A6). Its text names what it found: the forms' names, which are
    * the only values of the database in it and a release's own words, and fixed words for a row that names none.
    *
    * Asked once, as the first statement after the start lock, before the first gate, the start's own read of the
    * configured space's form ([[configuredForm]]) and the first migration: the start that it refuses has run no
    * statement of a migration and has asked for no other table, and its transaction, rolled back, leaves nothing.
    * First the catalogue is asked whether the table of the name has the column, in the schema where a start makes
    * its relations and not along the search path, as [[indexAndSize]] looks: a table of the name in a later schema
    * is another archive's. That reads the catalogue alone and takes no lock of the table. Without the column, as on
    * a database that only releases before migration 044 have started on, nothing more is asked. With it, the forms
    * are read from the table, as text whatever the column's type is and compared byte for byte whatever its
    * collation is (`COLLATE "C"`: two names are one form only where they are the same bytes; `"C"` is PostgreSQL's
    * own collation, named without its schema as every statement of this server names PostgreSQL's own objects, and
    * a search path on which another schema's object of such a name comes before `pg_catalog` is not supported:
    * docs/operations.md, "One archive per database"); the statement that names the column is sent only then,
    * because one that names a missing column fails. That read takes the table's `ACCESS SHARE` lock, which the
    * transaction keeps to its end: it waits only for a transaction that holds the table exclusively, and every
    * start reads and writes the table in any case, where it registers its profiles (IndexProfiles.register). */
  private def requireKnownVectorForms(c: Connection): Unit = {
    val (table,column)=("ch_embedding_spaces","vector_form")
    val recorded=Sql.one(c,"SELECT EXISTS(SELECT 1 FROM pg_attribute a JOIN pg_class r ON r.oid=a.attrelid JOIN pg_namespace n ON n.oid=r.relnamespace WHERE r.relname=? AND n.nspname=current_schema() AND a.attname=?)",table,column)(_.getBoolean(1)).contains(true)
    if(recorded) {
      val known=StoredVector.forms
      val unrecorded="no form recorded"
      val form=s"""$column::text COLLATE "C""""
      val unknown=Sql.rows(c,s"SELECT DISTINCT $form FROM $table WHERE $column IS NULL OR $form NOT IN(${known.map(_ => "?").mkString(",")})",known*)(r => Option(r.getString(1)).getOrElse(unrecorded)).sorted
      Check(unknown.isEmpty,"migration-required",s"this database holds an embedding space whose vectors are stored in a form that this release does not know (${unknown.mkString(", ")}); start the release that registered it, or a later one")
    }
  }
  /** What a gate of an index that a start builds decides on: the state of the index `index` (`valid`, `invalid`,
    * `missing`) and the bytes of the table `table` as PostgreSQL's function `size` measures a relation (0 where there
    * is none). Both are looked for in
    * the schema where a start makes its relations (the first of the connection's search path, as `CREATE TABLE IF NOT
    * EXISTS` and `CREATE INDEX IF NOT EXISTS` look), not along the path: a relation of the name in a later schema is
    * another archive's. The schema is found by its name as `current_schema()` gives it, as [[EmbeddingLedger.saved]]
    * finds it. The read of the size locks the table for as long as it reads and keeps no lock: it waits for a
    * transaction that holds the table exclusively. */
  private def indexAndSize(c: Connection,index: String,table: String,size: String): (String,Long) = {
    val own="FROM pg_class r JOIN pg_namespace n ON n.oid=r.relnamespace WHERE r.relname=? AND n.nspname=current_schema()"
    Sql.one(c,s"SELECT coalesce((SELECT CASE WHEN i.indisvalid THEN 'valid' ELSE 'invalid' END FROM pg_index i WHERE i.indexrelid=(SELECT r.oid $own)),'missing'),coalesce((SELECT $size(r.oid) $own),0)",index,table)(r => (r.getString(1),r.getLong(2))).get
  }
  /** [[indexAndSize]] with the bytes of the table's main relation, its heap. */
  private def indexAndHeap(c: Connection,index: String,table: String): (String,Long) = indexAndSize(c,index,table,"pg_relation_size")
  /** Migration 017 builds [[Database.candidateIndex]] inside the start's transaction only on a heap that this gate measures
    * at most `inlineBytes`; above it a missing index, and an invalid one (an interrupted concurrent build) at any size, refuse
    * the start with the operator's psql commands. The bound is of the heap as measured: on a first application of
    * migration 017 that migration's own backfill of `head_candidate` comes between the measure and the build, and the
    * heap at the build can be larger (on a reviewer's fixture 319,488 bytes for 163,840 measured). Asked three times. The first phase's ask, before its first migration, and the last
    * phase's first, after the start lock, keep nothing of the table: a start they refuse has neither waited for an
    * operator's concurrent build of the index nor disturbed it. Either can answer `valid` for an index whose drop
    * commits while its read of the size waits for the table, so the last phase asks once more under the table's
    * `SHARE` lock, which it holds from there to its end: between that ask and the build no other transaction drops
    * the index, leaves it invalid or grows the table. The last phase sets READ COMMITTED itself, as the first does: each
    * of its asks reads what is committed when it is made, not what was when the phase began to wait for the start
    * lock. The lock is the one migration 017 takes at its first statement on the table (`CREATE INDEX IF NOT EXISTS`
    * takes it whether or not the index exists), now before that migration's read of the schema ledger; on a first
    * application of 017 it comes before the migration's own exclusive locks on `ch_users`, `ch_sources`,
    * `ch_revisions` and the table, and is upgraded while held: there a writer that holds `ch_users` and then writes
    * the table, beside the start that holds the table and waits for `ch_users`, is a deadlock that the earlier order
    * let both finish. Where row 17 is recorded its wait is the one 017 had: for the table's writers, and for an
    * operator's concurrent build, reindex or drop of any index of the table, within the statement timeout; PostgreSQL
    * can find a deadlock between such a build and the waiting start and end one of the two (docs/operations.md,
    * "Upgrading to the epoch layout"). */
  private def requireCandidateIndex(c: Connection,inlineBytes: Long): Unit = {
    val (index,bytes)=indexAndHeap(c,Database.candidateIndex,"ch_archive_fragments")
    val psql="in psql as the table's owner (the serving release may keep running): SET statement_timeout=0; SET lock_timeout=0;"
    Check(index!="invalid","migration-required",s"index ${Database.candidateIndex} is invalid (an interrupted concurrent build); before starting this release, $psql DROP INDEX CONCURRENTLY ${Database.candidateIndex}; ${Database.candidateIndexBuild};")
    Check(index=="valid" || bytes<=inlineBytes,"migration-required",s"ch_archive_fragments has $bytes bytes, more than the $inlineBytes a start builds index ${Database.candidateIndex} on; before starting this release, $psql ${Database.candidateIndexBuild};")
  }
  /** Migration 038 builds [[Database.embeddingPartIndex]] inside the start's transaction only on a heap of at most
    * `inlineBytes`, by the rule of [[requireCandidateIndex]]: above it a missing index, and an invalid one (an
    * interrupted concurrent build) at any size, refuse the start with the operator's psql commands. Asked twice, under
    * the start lock both times. The first ask, before the start's first migration, refuses a start before it has
    * taken a table. The second, immediately before migration 038, applies the rule to what is there then: an index
    * dropped or left invalid, and a heap grown across the bound, since the first refuse the start by it, and its
    * transaction rolls back, with what its migrations did. A drop of the index can complete after the first ask only
    * until migration 010's `ALTER TABLE`, which every start runs and which holds the table exclusively to the end of
    * the start's transaction. That lock, which is not the gate's, keeps a drop out between the second ask and the
    * build: without it what remains there is two consecutive statements of one transaction. */
  private def requireEmbeddingPartIndex(c: Connection,inlineBytes: Long): Unit = {
    val (index,bytes)=indexAndHeap(c,Database.embeddingPartIndex,"ch_index_checkpoints")
    val psql="in psql as the table's owner (the serving release may keep running): SET statement_timeout=0; SET lock_timeout=0;"
    Check(index!="invalid","migration-required",s"index ${Database.embeddingPartIndex} is invalid (an interrupted concurrent build); before starting this release, $psql DROP INDEX CONCURRENTLY ${Database.embeddingPartIndex}; ${Database.embeddingPartIndexBuild};")
    Check(index=="valid" || bytes<=inlineBytes,"migration-required",s"ch_index_checkpoints has $bytes bytes, more than the $inlineBytes a start builds index ${Database.embeddingPartIndex} on; before starting this release, $psql ${Database.embeddingPartIndexBuild};")
  }
  /** The vector index of the configured dimensions ([[StoredVector.Piece.index]]) is built inside the start's transaction
    * only over search rows of at most `inlineBytes`, by the rule of [[requireCandidateIndex]]: above it a missing
    * index, and an invalid one (an interrupted concurrent build) at any size, refuse the start with the operator's psql
    * commands (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R7). The build evaluates the
    * index's predicate for every search row, also for a number of dimensions that no row has: that reads each row's
    * vector, which is stored out of line unless it is short, under a lock that stops every writer of search rows
    * until the start's transaction ends. So the size measured is the table's with its out-of-line values and without
    * its indexes (`pg_table_size`, which counts the index of the table's out-of-line store as well: a table without
    * a row measures one page); 0 where the start's schema has no such table yet. The index and the table are looked
    * for in the schema where the start makes its relations ([[indexAndSize]]).
    *
    * Asked twice, under the start lock both times, as [[requireEmbeddingPartIndex]] is. The first ask, before the
    * start's first migration, refuses a start before it has taken a table: the start holds its advisory lock by
    * then and nothing of the table, which the read of the size locks only while it reads. The second, immediately
    * before the statement that builds the index, applies the rule to what is there then: an index dropped or left
    * invalid, and a table grown across the bound, since the first ask refuse the start by it, and its transaction
    * rolls back, with what its migrations did. It reads what is committed when it is made, since the phase runs at
    * READ COMMITTED. No lock is taken for it. Every start holds the table from migration 002's `CREATE INDEX IF NOT
    * EXISTS ch_search_session` on in `SHARE` mode, and from migration 028's `ALTER TABLE` on exclusively, both to the
    * end of its transaction (observed in `pg_locks` with the statements of the migration files, on a database that
    * had them, PostgreSQL 18.7; OldSearchColumnsTest holds the first): a drop of the index, a concurrent build of it
    * and a write of a search row by another transaction can complete after the first ask only until migration 002 has
    * its lock. Those locks, which are not the gate's, keep all three out between the second ask and the build: without
    * them what remains there is two consecutive statements of one transaction. So the bound is of the table as the
    * second ask measures it.
    *
    * The index is found by its name and its validity: a valid index of the name with another definition is not
    * detected. The name is the start's own, and the command of the refusal builds the definition a start builds
    * ([[StoredVector.Piece.indexBuild]]). */
  private def requireSearchIndex(c: Connection,dimensions: Int,inlineBytes: Long): Unit = {
    val name=StoredVector.Piece.index(dimensions); val build=StoredVector.Piece.indexBuild(dimensions)
    val (index,bytes)=indexAndSize(c,name,"ch_search_chunks","pg_table_size")
    val psql="in psql as the table's owner (the serving release may keep running): SET statement_timeout=0; SET lock_timeout=0;"
    Check(index!="invalid","migration-required",s"index $name is invalid (an interrupted concurrent build); before starting this release, $psql DROP INDEX CONCURRENTLY $name; $build;")
    Check(index=="valid" || bytes<=inlineBytes,"migration-required",s"ch_search_chunks has $bytes bytes, more than the $inlineBytes a start builds index $name on; before starting this release, $psql $build;")
  }
  /** The form of the configured embedding space `space` as the database has it before this start's migrations, or as
    * this start will make it (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R21 as its section 17
    * amends it, A1). The form of the space's row; `piece` for a row of a registry that has no column of forms, which
    * a release before migration 044 wrote; and for a space without a row, also where the start's schema has no
    * registry yet, the form in which this start registers it ([[IndexProfiles.registers]]). The registry and its
    * column are looked for in the schema where the start makes its relations, as [[indexAndSize]] looks. Read under
    * the start lock, which every writer of the registry's forms holds: a start reads the row again once it has
    * registered the space, and fails, `internal`, where the two differ. With the form: whether the space has no row
    * there, so that this start registers it (amendment A15: [[StoredVector.Text.establish]]). */
  private def configuredForm(c: Connection,space: EmbeddingSpaceDescriptor): (StoredVector,Boolean) = {
    val own="FROM pg_class r JOIN pg_namespace n ON n.oid=r.relnamespace WHERE r.relname='ch_embedding_spaces' AND n.nspname=current_schema()"
    val (registry,forms)=Sql.one(c,s"SELECT EXISTS(SELECT 1 $own),EXISTS(SELECT 1 FROM pg_attribute a WHERE a.attrelid=(SELECT r.oid $own) AND a.attname='vector_form' AND NOT a.attisdropped)")(r => (r.getBoolean(1),r.getBoolean(2))).get
    val recorded=if(forms) StoredVector.of(c,space.id) else if(registry) Sql.one(c,"SELECT 1 FROM ch_embedding_spaces WHERE id=?",space.id)(_ => StoredVector.Piece) else None
    (recorded.getOrElse(IndexProfiles.registers(space)),recorded.isEmpty)
  }
  /** The word lists (migration 036). Ledger row 36 says that every search row has its list, every head its metadata
    * lists and that [[Database.wordIndex]] is valid. With the row, the index must be there and valid; the migration file
    * then finds every object and takes no lock. Without it, a start builds the lists itself, in this transaction, only
    * for an archive of at most `startupWordRows` search rows and `startupWordHeads` sources: the lists of the search
    * rows that have none (the expression of the trigger ch_search_words_written), the metadata lists of the heads that
    * have none, the index, the row. A larger archive refuses the start with the operator's script, which builds beside
    * the serving release. An invalid index (an interrupted concurrent build) refuses the start at any size. Nothing is
    * repeated here: a statement that fails (a search row retired meanwhile by a serving process, a chunk outside the
    * functions' domain) fails the start, which leaves nothing. From the migration file on, the triggers keep the lists
    * complete whichever release writes, so no start compares the tables of a large archive. */
  private def wordLists(c: Connection): Unit = {
    val (built,index)=Sql.one(c,"SELECT EXISTS(SELECT 1 FROM ch_schema_migrations WHERE version=36),coalesce((SELECT CASE WHEN indisvalid THEN 'valid' ELSE 'invalid' END FROM pg_index WHERE indexrelid=to_regclass(?)),'missing')",
      Database.wordIndex)(r => (r.getBoolean(1),r.getString(2))).get
    val script=Database.wordListsScript+" (docs/operations.md, \"Word lists\")"
    Check(index!="invalid","migration-required",s"index ${Database.wordIndex} is invalid (an interrupted concurrent build); before starting this release, in psql as the table's owner (the serving release may keep running): DROP INDEX CONCURRENTLY ${Database.wordIndex}; then run $script again")
    if(built) {
      Check(index=="valid","migration-required",s"index ${Database.wordIndex} is missing although the word lists are recorded as built; before starting this release run $script")
      migrate(c,"036_search_words.sql")
    } else {
      def more(table: String,bound: Int): Boolean = Sql.one(c,s"SELECT count(*) FROM (SELECT 1 FROM $table LIMIT ?) bounded",bound+1)(_.getInt(1)).get>bound
      List("ch_search_chunks" -> startupWordRows,"ch_sources" -> startupWordHeads).foreach { (table,bound) =>
        Check(!more(table,bound),"migration-required",s"$table has more than $bound rows and the word lists of this release are not built; before starting this release run $script")
      }
      migrate(c,"036_search_words.sql")
      Sql.exec(c,"""INSERT INTO ch_search_words(id,generation,session_id,revision,profile,ordinal,words)
        SELECT s.id,s.generation,s.session_id,s.revision,s.profile,ch.ordinal,ch_passage_words(ch.value) FROM ch_search_chunks s JOIN ch_chunks ch ON ch.id=s.id
        WHERE NOT EXISTS(SELECT 1 FROM ch_search_words w WHERE w.id=s.id)""")
      Sql.exec(c,"UPDATE ch_revision_info i SET words=ch_metadata_words(i.metadata,i.source) FROM ch_sources s WHERE i.session_id=s.id AND i.revision=s.revision AND i.words IS NULL")
      Sql.exec(c,s"CREATE INDEX IF NOT EXISTS ${Database.wordIndex} ON ch_search_words USING gin(words)")
      Sql.exec(c,"INSERT INTO ch_schema_migrations VALUES(36) ON CONFLICT DO NOTHING")
    }
  }
  /** Migration 035, the tokens' move to the library's table. A token row that it cannot carry refuses the start,
    * `migration-required`, before the move writes anything: the migration raises the SQLSTATE of
    * [[PostgresLifecycle.tokensNotCarriable]] with the number of such rows and nothing of a row, and the refusal names
    * that number and the operator's remedy. */
  private def moveTokens(c: Connection): Unit =
    try migrate(c,"035_shared_tokens.sql")
    catch { case refused: SQLException if refused.getSQLState==PostgresLifecycle.tokensNotCarriable =>
      val rows=PostgresLifecycle.notCarriableRows.findFirstMatchIn(String.valueOf(refused.getMessage)).map(_.group(1)).getOrElse(throw refused)
      throw DomainError("migration-required",PostgresLifecycle.tokensRefused(rows))
    }
  /** Migration 042 builds [[Database.placeIndex]] inside the start's transaction only on a heap of at most
    * `inlineBytes`, by the rule of [[requireCandidateIndex]]: above it a missing index, and an invalid one (an
    * interrupted concurrent build) at any size, refuse the start with the operator's psql commands, which are the
    * build and the statistics target of the index's expression ([[Database.placeIndexUnmeasured]]). The table is
    * migration 036's: before a start has made it the gate measures no byte and finds no index. Asked where
    * [[placeIndex]] says. */
  private def requirePlaceIndex(c: Connection,inlineBytes: Long): Unit = {
    val (index,bytes)=indexAndHeap(c,Database.placeIndex,"ch_search_words")
    val psql="in psql as the table's owner (the serving release may keep running): SET statement_timeout=0; SET lock_timeout=0;"
    val build=s"${Database.placeIndexBuild}; ${Database.placeIndexUnmeasured};"
    Check(index!="invalid","migration-required",s"index ${Database.placeIndex} is invalid (an interrupted concurrent build); before starting this release, $psql DROP INDEX CONCURRENTLY ${Database.placeIndex}; $build")
    Check(index=="valid" || bytes<=inlineBytes,"migration-required",s"ch_search_words has $bytes bytes, more than the $inlineBytes a start builds index ${Database.placeIndex} on; before starting this release, $psql $build")
  }
  /** Migration 045 builds [[Database.projectIndex]] inside the start's transaction only on a table of revisions'
    * rows of at most `inlineBytes`, by the rule of [[requireCandidateIndex]]: above it a missing index, and an
    * invalid one (an interrupted concurrent build) at any size, refuse the start with the operator's psql commands.
    * The build evaluates the index's expression, the first characters of the project of a row's `metadata`
    * ([[Database.projectKeyCharacters]]), for every row that is not marked, which reads that value where the row
    * keeps it, out of line where the row is large. So the size
    * measured is the table's with its out-of-line values and without its indexes (`pg_table_size`, as
    * [[requireSearchIndex]] measures; 0 where the start's schema has no such table yet). The index and the table
    * are looked for in the schema where the start makes its relations ([[indexAndSize]]).
    *
    * The commands for a missing index are two, since the index's predicate names the flag, which the database of a
    * release before the migration lacks: the column ([[Database.supersededColumn]]), then the build
    * ([[Database.projectIndexBuild]]). The column's command changes the catalog alone, but asks for the table's
    * `ACCESS EXCLUSIVE` lock, and every later statement on the table waits behind its request: it is printed with
    * a lock timeout of 5 s (as chronicle/scripts/build-036-search-words.sql gives the `ALTER TABLE` of the same
    * table), after which it fails and has changed nothing, and the build with none. For an invalid index the
    * column is there: the commands are the drop and the build.
    *
    * Asked twice, under the start lock both times, as [[requireEmbeddingPartIndex]] is. The first ask, before the
    * start's first migration, refuses a start before it has taken a table: the read of the size locks the table
    * only while it reads. The second, immediately before migration 045, applies the rule to what is there then: an
    * index dropped or left invalid, and a table grown across the bound, since the first ask refuse the start by
    * it, and its transaction rolls back, with what its migrations did. No lock is taken for it: every start holds
    * the table exclusively from migration 006's `ALTER TABLE` on, to the end of its transaction
    * (StartLockOrderTest's StartLocks), so between the second ask and the build no other transaction writes a
    * row of the table, builds or drops an index of it or leaves one invalid, and the bound is of the table as the
    * second ask measures it.
    *
    * The index is found by its name and its validity: a valid index of the name with another definition is not
    * detected, nor a column of the name with another definition. */
  private def requireProjectIndex(c: Connection,inlineBytes: Long): Unit = {
    val (index,bytes)=indexAndSize(c,Database.projectIndex,"ch_revision_info","pg_table_size")
    val psql="in psql as the table's owner (the serving release may keep running): SET statement_timeout=0;"
    Check(index!="invalid","migration-required",s"index ${Database.projectIndex} is invalid (an interrupted concurrent build); before starting this release, $psql SET lock_timeout=0; DROP INDEX CONCURRENTLY ${Database.projectIndex}; ${Database.projectIndexBuild};")
    Check(index=="valid" || bytes<=inlineBytes,"migration-required",s"ch_revision_info has $bytes bytes, more than the $inlineBytes a start builds index ${Database.projectIndex} on; before starting this release, $psql SET lock_timeout='5s'; ${Database.supersededColumn}; SET lock_timeout=0; ${Database.projectIndexBuild};")
  }
  /** The index of a list's place (migration 042) and the state the statements that read through it need of it: no
    * planner statistics of its expression, now and after any `ANALYZE`. Returns the lines of what it corrected.
    *
    * The gate ([[requirePlaceIndex]]) was asked once before the start's first migration; it is asked here again, for
    * what is there now. Then:
    *
    *  - The index is valid, the statistics target of its expression is 0 and no statistics of it are stored: the
    *    migration file finds the index and records itself; nothing is locked and nothing changes.
    *  - Anything else that the gate admits (no index on a table within the bound; an index that the operator built
    *    without the second command, or with an `ANALYZE` between the two): the table is locked in `SHARE` mode to
    *    the end of the start's transaction and the gate is asked a third time, so that what that ask finds the build
    *    finds: under the lock no other transaction builds or drops an index of the table, writes a list or analyzes
    *    it. The migration file builds a missing index and sets its target in this transaction. An index that was
    *    there with another target gets the target 0 by this start's own statement
    *    ([[Database.placeIndexUnmeasured]]), and statistics that are stored of the expression are removed
    *    (`pg_clear_attribute_stats`, PostgreSQL 18), each with a line.
    *
    * What was established on PostgreSQL 18.7: with the target 0 `ANALYZE` stores no row for the expression; a row
    * that an `ANALYZE` stored before the target was set stays, through the `ALTER INDEX`, through every later
    * `ANALYZE` (which neither replaces nor removes it) and through `REINDEX`; `pg_clear_attribute_stats` removes it,
    * for the table's owner, inside the transaction. A start corrects rather than refuses: both corrections are
    * catalog statements that read no row of the table, an automatic `ANALYZE` between the operator's two commands is
    * nobody's error, and a refusal would cost a round trip to the operator for a state that the start can end itself.
    * A role that may not correct (it does not own the table) fails the start with the statement's failure. The
    * statistics are looked for in `pg_stats`, where the table's owner sees them; `pg_statistic` itself is not the
    * service's to read. */
  private def placeIndex(c: Connection): List[String] = {
    val own="(SELECT r.oid FROM pg_class r JOIN pg_namespace n ON n.oid=r.relnamespace WHERE r.relname=? AND n.nspname=current_schema())"
    /** Whether the index is valid; the statistics target of its expression (none: the default); how many statistics of it are stored. */
    def state(): (Boolean,Option[Int],Int) = Sql.one(c,s"SELECT coalesce((SELECT i.indisvalid FROM pg_index i WHERE i.indexrelid=$own),false),(SELECT a.attstattarget FROM pg_attribute a WHERE a.attrelid=$own AND a.attnum=1),(SELECT count(*) FROM pg_stats st WHERE st.schemaname=current_schema() AND st.tablename=?)",
      Database.placeIndex,Database.placeIndex,Database.placeIndex)(r => (r.getBoolean(1),Option(r.getObject(2)).map(_ => r.getInt(2)),r.getInt(3))).get
    requirePlaceIndex(c,startupPlaceIndexBytes)
    if(state()==(true,Some(0),0)) { migrate(c,"042_search_words_place.sql"); Nil } else {
      Sql.exec(c,"LOCK TABLE ch_search_words IN SHARE MODE")
      requirePlaceIndex(c,startupPlaceIndexBytes)
      migrate(c,"042_search_words_place.sql")
      val (_,target,stored)=state()
      val retargeted=if(target.contains(0)) Nil else {
        Sql.exec(c,Database.placeIndexUnmeasured)
        List(s"index ${Database.placeIndex}: the statistics target of its expression set to 0 (it was ${target.fold("the default")(_.toString)})")
      }
      val removed=if(stored==0) Nil else {
        Sql.exec(c,s"SELECT pg_clear_attribute_stats(current_schema()::text,?,a.attname::text,false) FROM pg_attribute a WHERE a.attrelid=$own AND a.attnum=1",Database.placeIndex,Database.placeIndex)
        List(s"index ${Database.placeIndex}: the planner statistics of its expression removed")
      }
      retargeted++removed
    }
  }
  /** The projection of the directory into `ch_users`, written inside the library's installation (its `installing`, at
    * every start: also at one that finds every fingerprint current, since the master switch changes the projection
    * and no fingerprint): every user the store knows is disabled, then each declared user is written with its login,
    * whether it is enabled and its credential, and, while the imperative accounts are switched on, each active one is
    * enabled again with its own credential. */
  private def project(c: Connection,configured: List[DeclaredUser],accountsEnabled: Boolean): Unit = {
    Sql.exec(c,"UPDATE ch_users SET enabled=false")
    configured.foreach { u =>
      Sql.exec(c,"INSERT INTO ch_users(id,login,enabled,credential) VALUES(?,?,?,?) ON CONFLICT(id) DO UPDATE SET login=excluded.login,enabled=excluded.enabled,credential=excluded.credential",u.id,u.login,u.enabled,u.credential)
    }
    // Master switch off: the projections stay disabled by the statement above (suspended; rows, tokens and data kept).
    if(accountsEnabled) {
      Check(Sql.one(c,"SELECT count(*) FROM ponygirls_imperative_users i WHERE i.status='active' AND NOT EXISTS(SELECT 1 FROM ch_users u WHERE u.id=i.id)")(_.getInt(1)).contains(0),"internal","active imperative account without a user row")
      // Update only: a projection is created by the activating transaction, never here.
      Sql.exec(c,"UPDATE ch_users u SET enabled=true,credential=i.password_hash FROM ponygirls_imperative_users i WHERE i.id=u.id AND i.status='active'")
    }
  }
  override private[chronicle] def requireApproximateSearch(): Unit = {
    import ManifestAnnIndex.State.*
    val dimensions=db.profiles.preferred.embedding.dimensions
    val found=db.transaction(c => ManifestAnnIndex.state(c,dimensions))
    val remedy=found match {
      case Ready => return
      case Absent => "build and analyze the index before enabling approximate search"
      case Foreign => "an object of that name is not the expected index; resolve the conflict"
      case Invalid => "the build is unfinished or failed; check the build before repairing the index"
      case Pending => "the index is built but not usable in this snapshot; try again after older transactions finish"
    }
    val error=DomainError("config",s"Manifest ANN index ${ManifestAnnIndex.name(dimensions)} is $found; $remedy")
    error.initCause(ManifestAnnIndex.NotReady(found))
    throw error
  }

  /** The progress lines (the claim-order start fill's count) are reported after the whole start succeeded: a start that
    * fails reports none (its first transaction, the fill's, may have rolled back). */
  def start(declaration: ArchiveDeclaration,report: String => Unit): Unit = {
    var filled=Option.empty[String]
    var settled=Option.empty[EmbeddingLedger.Settled]
    var changed=Option.empty[EmbeddingSpaceChange.Record]
    var bound=Option.empty[ponygirls.retrieval.AdoptedManifest]
    var placed=List.empty[String]
    // The index of the dimensions, the profiles and the ledger are of one identity: the one the process was resolved to.
    Check(identity.manifest.id==EmbeddingSpaceDescriptor.from(config.embedding).id,"internal","the start's embedding identity is not the embedding space of its configuration")
    db.transaction { c =>
    // The first phase reads what earlier starts committed once it has the start lock (the ledger of adopted manifests:
    // EmbeddingLedger.record). It states the level it needs before its first statement, whatever the default of the
    // database or the role is; the runtime's reset at the next borrow gives the connection its default back.
    c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED)
    Sql.exec(c,PostgresTransferFence.StartLock)
    val transferLayout=PostgresTransferFence.requireActive(c)
    requireKnownVectorForms(c)
    requireCandidateIndex(c,startupCandidateIndexBytes)
    requireEmbeddingPartIndex(c,startupEmbeddingPartIndexBytes)
    val dimensions=SearchPolicy.dimensions(config)
    // The vector index over the search rows, with its gate, is of a configured space of the form `piece` alone.
    val space=EmbeddingSpaceDescriptor.from(config.embedding)
    val (form,registers)=configuredForm(c,space)
    if(form==StoredVector.Piece) requireSearchIndex(c,dimensions,startupSearchIndexBytes)
    requirePlaceIndex(c,startupPlaceIndexBytes)
    requireProjectIndex(c,startupProjectIndexBytes)
    List("001.sql","002.sql","003_index_progress.sql","004_collector_progress.sql","005_static_tokens.sql","006_archive_projection.sql","007_owner_profiles.sql","008_problem_passages.sql","009_transient_security_epoch.sql","010_index_checkpoints.sql","011_context_coverage.sql","012_reindex_cohorts.sql","013_revision_bindings.sql","014_renewable_sessions.sql","015_annotation_attempts.sql","020_persistent_sessions.sql").foreach(migrate(c,_))
    requireRetiredModelIdentityMigrated(c)
    migrate(c,"021_model_identity_retired.sql")
    requireRetiredPassageFormatsMigrated(c)
    migrate(c,"022_passage_formats_retired.sql")
    migrate(c,"024_epoch_layout.sql")
    migrate(c,"025_uploads.sql")
    migrate(c,"026_staged_generations.sql")
    migrate(c,"027_window_reuse.sql")
    migrate(c,"028_generation_lineage.sql")
    migrate(c,"029_transient_failures.sql")
    migrate(c,"030_operate_jobs.sql")
    migrate(c,"031_annotation_provenance.sql")
    IndexingPreferenceSql.initialize(c)
    db.searchUnits.initialize(c)
    migrate(c,"032_indexing_eligibility.sql")
    migrate(c,"033_claim_order.sql")
    migrate(c,"037_embedding_manifests.sql")
    // Again: the index can have been dropped, and the heap have grown, since the first ask.
    requireEmbeddingPartIndex(c,startupEmbeddingPartIndexBytes)
    migrate(c,"038_embedding_part_index.sql")
    migrate(c,"039_chunk_vector_nullable.sql")
    migrate(c,"040_embedding_space_change.sql")
    migrate(c,"041_model_readings.sql")
    // The old search columns (word-search specification R24): the index ch_search_fts goes, both document columns are nullable.
    migrate(c,"043_old_search_columns.sql")
    migrate(c,"044_text_vectors.sql")
    // Again: the index can have been dropped or left invalid, and the table have grown, since the first ask. Within
    // the bound, or the index is there: the flag and the index where the catalog lacks them, or nothing.
    requireProjectIndex(c,startupProjectIndexBytes)
    migrate(c,"045_superseded_revisions.sql")
    // 045-059 are left to the embedding-models line of work (its branches use 045): the search index's journal is 060-063.
    migrate(c,"060_pieces_preparation.sql")
    migrate(c,"061_pieces_switch.sql")
    migrate(c,"062_pieces_carry.sql")
    migrate(c,PostgresLifecycle.piecesFillMigration)
    migrate(c,PostgresLifecycle.piecesSweepMigration)
    // 065 is not repeatable (it creates the prune notices, their trigger and the upgrade seed): once, under its marker.
    val pruneVersion=PostgresLifecycle.piecesPruneVersion
    if(Sql.one(c,"SELECT 1 FROM ch_schema_migrations WHERE version=?",pruneVersion)(_ => true).isEmpty) {
      migrate(c,PostgresLifecycle.piecesPruneMigration)
      Sql.exec(c,"INSERT INTO ch_schema_migrations VALUES(?)",pruneVersion)
    }
    // 066 is repeatable: every start runs it, and its marker is recorded once.
    migrate(c,PostgresLifecycle.filePlacementMigration)
    Sql.exec(c,"INSERT INTO ch_schema_migrations VALUES(?) ON CONFLICT DO NOTHING",PostgresLifecycle.filePlacementVersion)
    // 067 is not repeatable (it creates the transfer control row with the archive's identity): once, when the fence
    // is not installed; it records its own marker.
    if(!transferLayout) {
      migrate(c,PostgresTransferFence.Migration)
      PostgresTransferFence.register(c)
    }
    val reservations=PostgresLifecycle.fileReservationsVersion
    if(Sql.one(c,"SELECT 1 FROM ch_schema_migrations WHERE version=?",reservations)(_ => true).isEmpty) {
      migrate(c,PostgresLifecycle.fileReservationsMigration)
      Sql.exec(c,"INSERT INTO ch_schema_migrations VALUES(?)",reservations)
    }
    val proof=PostgresLifecycle.heldProofVersion
    if(Sql.one(c,"SELECT 1 FROM ch_schema_migrations WHERE version=?",proof)(_ => true).isEmpty) {
      migrate(c,PostgresLifecycle.heldProofMigration)
      Sql.exec(c,"INSERT INTO ch_schema_migrations VALUES(?)",proof)
    }
    val restore=PostgresLifecycle.heldRestoreVersion
    if(Sql.one(c,"SELECT 1 FROM ch_schema_migrations WHERE version=?",restore)(_ => true).isEmpty) {
      migrate(c,PostgresLifecycle.heldRestoreMigration)
      Sql.exec(c,"INSERT INTO ch_schema_migrations VALUES(?)",restore)
    }
    val receipts=PostgresLifecycle.rootReceiptVersion
    if(Sql.one(c,"SELECT 1 FROM ch_schema_migrations WHERE version=?",receipts)(_ => true).isEmpty) {
      migrate(c,PostgresLifecycle.rootReceiptMigration)
      Sql.exec(c,"INSERT INTO ch_schema_migrations VALUES(?)",receipts)
      PostgresTransferFence.requireActive(c)
    }
    migrate(c,PostgresLifecycle.indexLaneMigration)
    Sql.exec(c,"INSERT INTO ch_schema_migrations VALUES(?) ON CONFLICT DO NOTHING",PostgresLifecycle.indexLaneVersion)
    migrate(c,PostgresLifecycle.generationAnnotatorMigration)
    Sql.exec(c,"INSERT INTO ch_schema_migrations VALUES(?) ON CONFLICT DO NOTHING",PostgresLifecycle.generationAnnotatorVersion)
    // After 001.sql's supersession (above): only the jobs that stay unfinished are filled. Reported once the start succeeded.
    filled=Some(ArchiveLifecycle.startFillLine(ClaimOrderSeed.startFill(c)))
    // 001.sql (above) ends the previous process's older jobs superseded: their kept parts go with them (ANNOT2).
    AnnotationPartials.supersededAtStart(c)
    // Again: the index can have been dropped, and the table have grown, since the first ask. Within the bound, or the
    // index is there: the build, or nothing.
    if(form==StoredVector.Piece) {
      requireSearchIndex(c,dimensions,startupSearchIndexBytes)
      Sql.exec(c,s"CREATE INDEX IF NOT EXISTS ${StoredVector.Piece.index(dimensions)} ${StoredVector.Piece.indexDefinition(dimensions)}")
    }
    // The ledger of adopted manifests, before the space of the manifest is registered.
    EmbeddingLedger.record(c,identity)
    bound=Some(EmbeddingLedger.bound(c,identity))
    // The declaration's profiles, registered by this adapter's own statements (as IndexProfileCatalog.register runs them).
    declaration.profiles.profiles.foreach(IndexProfiles.register(c,_))
    // The configured space has a row now: in the form that the gate above was decided on.
    Check(StoredVector.of(c,space.id).contains(form),"internal","the configured embedding space is not registered in the form that the start read before its migrations")
    // Of the form `text`: the space's two tables, their indexes and its trigger, made where the catalog has none of
    // them and this start registered the space, and found where it has all; any other state refuses the start.
    form match {
      case text: StoredVector.Text => text.establish(c,registers)
      case StoredVector.Piece => ()
    }
    val configured=declaration.users
    // Refused before a user is written (the phase leaves nothing either way): the rule of every store's start.
    DeclaredDirectoryRule(configured.map(user => user.id -> user.login))
    try AccountSql.initialize(c)
    catch { case failure: AccountFailure => throw DomainError(failure.code,"the shared account tables of this database are of a schema version that this release does not know") }
    try {
      ImperativeAccountSql.initialize(c)
      // The browser sessions move to the library's table, read with the credentials as the last start left them.
      migrate(c,"034_shared_sessions.sql")
      // The tokens move to the library's table; a row that cannot be carried refuses the start before any write.
      moveTokens(c)
      // The installation of the declared directory and of the configured tokens, the library's, in its order: the
      // directory's exclusion; the shared check (a configured id or login equal to an imperative account that has been
      // active fails closed, with the master switch on or off, before the upsert of `project` could adopt that
      // account's row); the exclusion of the owners it writes; the refusals of the configured tokens, judged on the
      // rows as they are then (a configured id that a token of another owner or an issued token holds, a configured
      // secret that another token holds, an owner whose issued tokens that are not revoked and configured tokens
      // together exceed the limit); `installing`, in which the projection is written, user rows before any session's
      // or token's row; the fingerprints; the removal of every session that is not live under the directory being
      // installed (a changed credential, a disabled or removed user, an end that passed, and every imperative
      // account's while the master switch is off), each of which advances the security epoch through its trigger;
      // then the configured tokens: one that the declaration no longer has is removed, one whose row differs is
      // written again with its secret's hash, name and scopes and is active, its time of creation kept, and a new one
      // is added. Issued tokens stay, whatever their owner's state.
      val directory=DeclaredUsers.directoryOf(configured)
      // The switch of the imperative accounts, as the declaration has it: with it off no imperative account is in the
      // directory being installed, and their sessions end.
      val accountsEnabled=declaration.accountsEnabled
      // Read here, where the step that needs them begins: the installation takes them with the directory, before it
      // writes a user. All of them, also when there is none: a configured token that is no longer declared is removed.
      val managed=declaration.tokens.map(token => ManagedToken(token.id.toString,token.owner,token.hash,token.name,ChronicleAccounts.stored(token.scopes,token.operateJobs))).toVector
      ChronicleAccounts.installing(new AccountEffects {
        def installing(): Unit = project(c,configured,accountsEnabled)
        def sessionEnded(owner: String,sessionId: String): Unit = ()
      }).install(c,accountsEnabled,directory,directory.users,Some(managed))
    } catch { case failure: AccountFailure => throw DomainError(failure.code,PostgresLifecycle.installationRefused) }
    wordLists(c)
    // The lists' table is there now: the index of a list's place, and its expression without statistics. Reported once the start succeeded.
    placed=placeIndex(c)
    Sql.exec(c,"INSERT INTO ch_owner_targets(owner,profile) SELECT id,? FROM ch_users ON CONFLICT DO NOTHING",declaration.profiles.preferred.profile)
    // Every user having a target now: the owners of the preferred profile's annotation identity on another embedding
    // space move to it, with their jobs. Then the record that the database holds of the latest retargeting, this
    // start's or an earlier one's, for the line told once the start succeeded.
    EmbeddingSpaceChange.retarget(c,declaration.profiles.preferred.profile)
    changed=EmbeddingSpaceChange.latest(c)
    // After an adoption: the owners whose target stays a profile of another embedding space, which the retargeting
    // did not move.
    val stranded=identity.decision match {
      case ponygirls.retrieval.Adoption.Adopted(manifest,_) => EmbeddingLedger.stranded(c,manifest)
      case _ => 0
    }
    settled=Some(EmbeddingLedger.Settled(identity.decision,stranded))
    // Migration 009 drops and recreates triggers on ch_users and ch_members at every start. Its
    // table locks last through commit and exclude serving writers (which must write those rows
    // before their admission facts), so these READ COMMITTED pages cannot race their changes.
    db.searchUnits.reconcileAdmission(c)
    }
    ArchiveProjection.backfill(db)
    db.transaction { c =>
      // As the first phase: the level this phase needs, whatever the default of the database or the role is.
      c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED)
      Sql.exec(c,PostgresTransferFence.StartLock)
      PostgresTransferFence.requireActive(c)
      // Again: the backfill since the first check can have grown the table.
      requireCandidateIndex(c,startupCandidateIndexBytes)
      // And again under the lock migration 017 takes first on the table: what this ask finds, the build finds.
      Sql.exec(c,"LOCK TABLE ch_archive_fragments IN SHARE MODE")
      requireCandidateIndex(c,startupCandidateIndexBytes)
      migrate(c,"017_head_literal_candidates.sql")
    }
    filled.foreach(report)
    placed.foreach(report)
    settled.foreach(_.lines.foreach(told))
    changed.foreach(record => told(record.line))
    handed.set(bound)
  }
  /** Check standing under the same start lock that protects ClaimOrderSeed.reseed. */
  def reseedClaimOrder(): ClaimOrderReseed = db.transaction { c =>
    c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED)
    Sql.exec(c,PostgresTransferFence.StartLock)
    PostgresTransferFence.requireActive(c)
    ClaimOrderSeed.reseed(c)
  }
  def activeImperativeAccounts(): Int = db.transaction(Database.activeImperativeAccounts)
  def imperativeAccountsSealedByAnotherKey(keyId: String): Int = db.transaction(Database.imperativeAccountsSealedByAnotherKey(_,keyId))
}
object PostgresLifecycle {
  private val piecesFillMigration="063_pieces_fill.sql"
  private val piecesSweepMigration="064_pieces_sweep.sql"
  private val piecesPruneMigration="065_pieces_prune.sql"
  private val filePlacementMigration="066_file_placement.sql"
  private val fileReservationsMigration="068_file_reservations.sql"
  private val heldProofMigration="069_held_pieces_proof.sql"
  private val heldRestoreMigration="070_held_restore_preparation.sql"
  private val rootReceiptMigration="071_transfer_root_receipt.sql"
  private val indexLaneMigration="072_index_lane.sql"
  private val generationAnnotatorMigration="073_generation_annotator.sql"
  private def versionOf(name: String): Int = name.takeWhile(_!='_').toInt
  /** The marker of the prune migration. It is not the latest migration: a start runs it once, when this marker is
    * absent, and a fixture that removes the prune schema removes this marker with it. */
  private[chronicle] val piecesPruneVersion: Int = versionOf(piecesPruneMigration)
  /** The marker of the file-placement migration: a fixture that removes its schema removes this marker with it. */
  private[chronicle] val filePlacementVersion: Int = versionOf(filePlacementMigration)
  private[chronicle] val fileReservationsVersion: Int = versionOf(fileReservationsMigration)
  private val heldProofVersion=versionOf(heldProofMigration)
  private val heldRestoreVersion=versionOf(heldRestoreMigration)
  private[chronicle] val rootReceiptVersion=versionOf(rootReceiptMigration)
  private val indexLaneVersion=versionOf(indexLaneMigration)
  private[chronicle] val generationAnnotatorVersion=versionOf(generationAnnotatorMigration)
  /** The layout at which a transfer was released: the root-receipt migration, which stays put when a later migration is registered
    * (`searchFillSchema._2` moves). A completed transfer of any layout from this one up to the current one is served. */
  private[chronicle] val transferReleaseLayout: Int = rootReceiptVersion
  // The final registered migration and all markers a completed start leaves, including those from
  // ArchiveProjection.backfill and wordLists. Maintenance checks these without running a start.
  private[chronicle] val searchFillSchema = {
    val version=generationAnnotatorVersion
    (generationAnnotatorMigration,version,Set(2,3,6,8,9,14,17,20,21,22) ++ (24 to 29) ++ (31 to 45) ++ (60 to version))
  }
  /** The refusal of a start whose installation of the declared users and of the configured tokens the shared account
    * library refused, or whose account tables are of a schema this release does not know. The library refuses with
    * one code and names no cause, so this one text stands for each of them (owner decision Q341: the operator learns
    * that the declaration collides and the kinds of collision, not which one): a declared id or login that an
    * imperative account has taken; a configured token's id that a token of another owner or an issued token holds; a
    * configured token's secret that another token holds; an owner whose issued tokens that are not revoked and
    * configured tokens together exceed TokenPolicy.maximumPerOwner. */
  private[chronicle] val installationRefused =
    "configured users or tokens conflict with stored accounts or tokens (an id, a login or a token's secret already held, or more than 100 tokens of one owner) or with the account schema"
  /** The SQLSTATE with which migration 035 refuses to move the tokens while a row of `ch_tokens` cannot be carried. */
  private[chronicle] val tokensNotCarriable = "CH035"
  /** The number of such rows in what the migration raises: its text is the migration's own, and only the digits are
    * taken from it. */
  private val notCarriableRows = "holds ([0-9]+) tokens".r
  /** The refusal of a start whose move of the tokens found `rows` rows that it cannot carry: the count and the
    * remedy, and nothing of a row. */
  private[chronicle] def tokensRefused(rows: String): String =
    s"ch_tokens holds $rows tokens that cannot be moved to the shared account tables; list them with chronicle/scripts/check-shared-credentials.sql (mode=list), remove them by id with the server stopped, then start again"
  /** A one-shot command's archive: its lifecycle on a pool of its own (Database.command: the process's service pool in
    * the compatible sizing, opened on use, so a migration beside a serving process stays within the role's headroom),
    * with what `config` declares, under the embedding identity `config` was resolved to; `told` as the lifecycle's.
    * `count`: the count before a change of the embedding space on that pool, for the candidates it is given
    * ([[EmbeddingChangeCount]]), which is no part of a start. Closing it closes the pool. */
  final class Command private[PostgresLifecycle] (db: Database,val lifecycle: ArchiveLifecycle,val declaration: ArchiveDeclaration,
      val count: List[String] => EmbeddingChangeCount,private[chronicle] val fill: (FiniteDuration,String => Unit) => IO[Boolean],
      searchFill: SearchFill) extends AutoCloseable {
    private[chronicle] val verify=new SearchVerify(new PostgresSearchVerify(db,searchFill),cats.effect.IO.sleep(SearchVerify.SecondLookPause))
    def close(): Unit = db.close()
  }
  def command(config: Config,identity: EmbeddingResolution,told: String => Unit): Command = {
    val catalog=IndexProfileCatalog.current(config)
    val db=Database.command(config,catalog)
    val fill=new SearchFill(db,identity,SearchFill.Retries,SearchFill.RetryPause)
    lazy val published=new SearchFill.PublishedArchive(db,config)
    new Command(db,new PostgresLifecycle(db,config,identity,told),ArchiveDeclaration.of(config,catalog),
      new EmbeddingChangeCount(db,config,identity,_,EmbeddingChangeCount.once),(pace,print) => fill.run(published,pace,print),fill)
  }
}

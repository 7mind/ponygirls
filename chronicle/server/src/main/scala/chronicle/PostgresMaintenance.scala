package chronicle

import cats.effect.IO
import cats.syntax.all.*
import java.time.Clock
import java.util.UUID
import scala.concurrent.duration.FiniteDuration

/** [[StorageMaintenance]] on PostgreSQL, the upkeep of the epoch layout and of the generations (append-only ingest spec
  * §3, §4.6; ingest-limits spec §5.2.4, §5.2.5, §5.6.2): clears the head-candidate mask of superseded epochs' fragments,
  * then marks them pruned; deletes the epochs of purged sources; sweeps part uploads (expires passed leases, deletes the
  * staging of attempts that ended, deletes old terminal attempts); merges the fragment trigram index's pending list
  * and marks the revisions' rows that a later publication of their session superseded ([[SupersededRevisions]];
  * migration 045); deletes the staged generations no run will continue; completes the retirement of replaced lineages, replaced
  * generations' search rows, explicitly retired generations' derived rows and superseded ranges of search rows; removes
  * the embedding parts of ended runs with the references that name them ([[IndexCheckpoints]], ''What is kept''). A
  * retirement of search rows takes the vectors of their chunks with them (`ch_chunks.embedding` becomes NULL; migration
  * 039): the chunk's text stays, and every view that read it reads it as before. Reads
  * of a session and of raw files never depend on it, and no hit of a search does (they join on the head's epoch and
  * count, and on the published generation); whether a semantic search is answered at all can, while the entries a
  * pass has not yet removed fill its scan's budget ([[StorageMaintenance]], ''Search''). Each
  * statement touches at most `rowsPerStatement` rows (a unit of a retirement of search rows has the bound of
  * `PassageStorage.vectorRowsPerStatement`), the merge the pending list, in a transaction of its own on `db`
  * (the server's: `Database.maintenance`, every transaction behind the publication gate). The removal of embedding
  * parts has bounds of its own, because a part is large (its vectors as text, out of line): a statement removes at most
  * `partsPerStatement` parts, and a pass makes at most `statementsPerPass` such statements, so an archive that holds
  * many parts of ended runs (the first passes of the release that began to remove them) loses them over many passes,
  * a bounded amount of write-ahead log a pass; a pass that removed any logs their number in one line. The marking of
  * superseded revisions is bounded likewise, because each mark is a new version of its row: a statement marks at
  * most `marksPerStatement` rows, and a pass makes at most `markStatementsPerPass` such statements, so an archive
  * whose superseded rows are not marked (after the release that began to mark them) has them marked over several
  * passes; a pass that marked any logs their number in one line. A marking that fails does not fail its step: a mark
  * that is late costs time and never an answer, where the steps after it can decide whether a search is answered;
  * the failure is logged in one line and the pass goes on (`tune`).
  *
  * How the port's guarantees are kept here: a writer's rows are passed by (`FOR UPDATE SKIP LOCKED`) or its source is
  * left for a later pass (the try of the source's ingest lock, `pg_try_advisory_xact_lock`); a retry and the sweep of a
  * staged generation meet on the job's row (`FOR SHARE OF j`); two retirements of one generation, lineage or range meet
  * on its retirement row (`FOR UPDATE`); a unit of a retirement of search rows passes by the chunks and the search rows
  * that another transaction holds (`SKIP LOCKED`: a purge, the operator's script that clears unserved vectors, a unit
  * of another retirement) and leaves its retirement queued for a later pass, so it waits for no row lock while it holds
  * one; such a unit changes nothing of a chunk whose generation is staged or that a source's published generation holds
  * (`PassageStorage.unserve`: "It never removes committed content" does not rest on what was queued), and a pass
  * that meets a retirement naming such chunks leaves it queued and says so in one warning line (`retire`); a removal
  * of embedding parts locks no job and no source (a run that has ended
  * stays ended) and waits for no row: a part, or a reference to one, that another transaction holds is passed by for a
  * later pass (`IndexCheckpoints.removeEnded`); a marking of superseded revisions locks no source and no generation
  * (a mark that is right stays right, [[SupersededRevisions]]) and waits for no row either: a row that another
  * transaction holds (another marking, a purge that deletes it) is passed by for a later pass; the delete guard of migration 024 refuses the deletion of a row below a count
  * of a revision of its epoch, behind the floors the sweeps compute; a merge that the statement timeout cuts off fails
  * the pass. The last statement of an abandoned staged generation's removal deletes its row of `ch_generations`, and
  * migration 009's trigger on that table advances the security epoch in that transaction: what the port says the
  * security epoch tells of `sweepStaged`. No other statement of a pass fires a trigger of the epochs.
  *
  * The stored vectors of a space of the form `text` to which no reference is left go in `deletePurged`, before
  * anything else of it, and in `retire`, before the embedding parts (`eraseVectors`; [[TextVectorErasure]]). An
  * erasing unit is one transaction for one space and one owner. It asks for the owner's lock first, exclusively,
  * while it holds no lock of a table or a row, and waits for it a bounded time, after which the owner is passed over
  * and the pass goes on: so it waits for that owner's publication batches in flight, and they for nothing of it.
  * Granted the lock, it reads the space's row and then, in one statement, the queue's rows of its owner, the space's
  * reference table and the owner's vector rows, which only that owner's batches lock, and those wait behind it. A
  * start locks none of those tables exclusively but in the transaction that creates them (migration 044 the queue
  * and, at its first application alone, `ch_embedding_spaces`; the start that registers a space its two tables), so a
  * unit's order of tables crosses no order of a start's. */
final class PostgresMaintenance private[chronicle] (db: Database,logger: logstage.IzLogger,partsPerStatement: Int,statementsPerPass: Int,
    vectorsPerStatement: Int,vectorLockWait: FiniteDuration,marksPerStatement: Int,markStatementsPerPass: Int,indexCollection: PiecesCollection,indexSweep: PiecesSweep,
    files: Option[PostgresFileWrites.Staging],armUnnamedReclaim: Boolean) extends StorageMaintenance {
  /** The production bounds of the marking of superseded revisions; the store placement of file bytes. */
  private[chronicle] def this(db: Database,logger: logstage.IzLogger,partsPerStatement: Int,statementsPerPass: Int,
    vectorsPerStatement: Int,vectorLockWait: FiniteDuration,indexCollection: PiecesCollection,indexSweep: PiecesSweep) =
    this(db,logger,partsPerStatement,statementsPerPass,vectorsPerStatement,vectorLockWait,PostgresMaintenance.rowsPerStatement,PostgresMaintenance.markStatementsPerPass,indexCollection,indexSweep,None,false)
  
  private[chronicle] def this(db: Database,logger: logstage.IzLogger,partsPerStatement: Int,statementsPerPass: Int,
    vectorsPerStatement: Int,vectorLockWait: FiniteDuration,indexCollection: PiecesCollection) =
    this(db,logger,partsPerStatement,statementsPerPass,vectorsPerStatement,vectorLockWait,indexCollection,
      PostgresMaintenance.sweep(db,db.searchUnits,PiecesSweep.attemptsPerPass))
  /** The bounds of the marking as given, and the production collection and sweep of the search index. */
  def this(db: Database,logger: logstage.IzLogger,partsPerStatement: Int,statementsPerPass: Int,vectorsPerStatement: Int,vectorLockWait: FiniteDuration,marksPerStatement: Int,markStatementsPerPass: Int) =
    this(db,logger,partsPerStatement,statementsPerPass,vectorsPerStatement,vectorLockWait,marksPerStatement,markStatementsPerPass,
      PostgresMaintenance.collection(db.searchUnits,PiecesCollection.stepsPerNamespace,Clock.systemUTC()),
      PostgresMaintenance.sweep(db,db.searchUnits,PiecesSweep.attemptsPerPass),None,false)
  private[chronicle] def this(db: Database,logger: logstage.IzLogger,stepsPerNamespace: Int,clock: Clock) =
    this(db,logger,PostgresMaintenance.partsPerStatement,PostgresMaintenance.statementsPerPass,TextVectorErasure.vectorsPerStatement,
      TextVectorErasure.vectorLockWait,PostgresMaintenance.collection(db.searchUnits,stepsPerNamespace,clock))
  def this(db: Database,logger: logstage.IzLogger,partsPerStatement: Int,statementsPerPass: Int,vectorsPerStatement: Int,vectorLockWait: FiniteDuration) =
    this(db,logger,partsPerStatement,statementsPerPass,vectorsPerStatement,vectorLockWait,
      PostgresMaintenance.collection(db.searchUnits,PiecesCollection.stepsPerNamespace,Clock.systemUTC()))
  /** The production bounds of the removal of embedding parts and of the erasure of unreferenced vectors. */
  def this(db: Database,logger: logstage.IzLogger,clock: Clock) = this(db,logger,PiecesCollection.stepsPerNamespace,clock)
  def this(db: Database,logger: logstage.IzLogger) = this(db,logger,Clock.systemUTC())
  import PostgresMaintenance.rowsPerStatement
  private val fileCleanup=files.map(new PostgresFileCleanup(db,_,armUnnamedReclaim))
  private def transaction[A](f: java.sql.Connection => A): IO[A] = IO.blocking(db.transaction(f))
  private def repeatWhile(step: IO[Boolean]): IO[Unit] = step.flatMap(more => if(more) repeatWhile(step) else IO.unit)

  def pruneCandidates: IO[Unit] =
    transaction(c => Sql.rows(c,"SELECT id FROM ch_epochs WHERE candidates='prune' ORDER BY id")(_.getObject(1,classOf[UUID]))).flatMap(_.traverse_(pruneEpoch))
  /** Clears the candidates in key order from a cursor; a row locked elsewhere is skipped and left for a later pass. */
  private def pruneEpoch(epoch: UUID): IO[Unit] = {
    def from(position: Int,part: Int): IO[Unit] = transaction { c =>
      Sql.one(c,s"""WITH batch AS MATERIALIZED(SELECT position,part FROM ch_epoch_fragments WHERE epoch=? AND (position,part)>(?,?) AND head_candidate
          ORDER BY position,part LIMIT $rowsPerStatement FOR UPDATE SKIP LOCKED),
        cleared AS (UPDATE ch_epoch_fragments f SET head_candidate=false FROM batch b WHERE f.epoch=? AND f.position=b.position AND f.part=b.part)
        SELECT count(*) OVER (),position,part FROM batch ORDER BY position DESC,part DESC LIMIT 1""",epoch,position,part,epoch)(r => (r.getInt(1),r.getInt(2),r.getInt(3)))
    }.flatMap {
      case Some((cleared,last,lastPart)) if cleared==rowsPerStatement => from(last,lastPart)
      case _ => transaction(c => Sql.exec(c,"UPDATE ch_epochs SET candidates='pruned' WHERE id=? AND candidates='prune' AND NOT EXISTS(SELECT 1 FROM ch_epoch_fragments WHERE epoch=? AND head_candidate)",epoch,epoch)).void
    }
    from(-1,-1)
  }

  /** Writers leave up to `EpochWriter.fragmentIndexMergeBytes` of the fragment trigram index unmerged, and every search
    * through the index scans that pending list: the pass merges it (with `maintenance_work_mem`) so that the cost ends one
    * interval after the last write. It merges until the list is empty, what writers append meanwhile included; a writer
    * whose insert crosses the limit meanwhile leaves its own merge to it instead of waiting. A merge the statement timeout
    * cuts off fails the pass, and the next pass merges the list again.
    *
    * Then the marks of superseded revisions ([[markSuperseded]]), in transactions of their own behind the merge's:
    * what changes is which rows the index of the unmarked rows holds, and no answer of any port. A marking that
    * fails does not fail the step: it is logged, and the step ends normally. So a pass whose merge fails marks
    * nothing, and a pass whose marking fails runs its later steps. */
  def tune: IO[Unit] =
    transaction(c => Sql.one(c,"SELECT gin_clean_pending_list('ch_epoch_fragments_lower_trgm')")(_.getLong(1))).void *> markSuperseded
  /** The marks of superseded revisions, of every session ([[SupersededRevisions]]; migration 045): the rows below
    * their session's published revision that are not marked. They are what the worker's retirement did not mark
    * right after its switch (PostgresArchive.retire): the publications of a release before the migration, a worker
    * that stopped between its switch and its retirement, a retirement that failed, a row that a marking passed
    * over. Marking units ([[SupersededRevisions.mark]]) one after another, each a transaction of its own of at most
    * `marksPerStatement` rows, at most `markStatementsPerPass` of them, until one marks fewer rows than
    * `marksPerStatement` (none are left, or it passed some over); the next pass goes on. A pass so marks at most
    * `marksPerStatement` times `markStatementsPerPass` rows. A unit that finds nothing to mark changes no row.
    * What the pass marked is logged in one line.
    *
    * A unit that fails ends the marking of this pass, and nothing else of the pass: no further unit is made, the
    * line of what the earlier units marked is logged, then one line at WARN that names the marking and has the
    * failure as the line of a failed pass has it ([[StorageFailure.reported]]), and the effect ends normally, so
    * `tune` does and the pass goes on to its later steps; the next pass marks again. What the failed unit left
    * depends on where it failed. A unit whose statement the database refused, or that failed before its commit
    * was sent, has changed nothing: its transaction is rolled back. A unit can also be reported failed after its
    * commit was sent, when the answer to the commit is lost or the connection fails as it is given back
    * (ponygirls.runtime.JdbcTransactionEngine reports an error of the commit itself as the unit's failure, and an
    * error of releasing the connection after the commit too): the unit's rows may then be marked, all of them,
    * since the unit is one transaction, and rightly, since a mark is right whenever its statement makes it
    * ([[SupersededRevisions]]). They are not in the logged count, which is of the units that answered. The next
    * pass goes on from what it finds.
    *
    * The marks are an optimisation (a late or missing one costs time and never an answer, [[SupersededRevisions]]),
    * and the steps after `tune` are those whose delay can refuse a search by meaning ([[StorageMaintenance]],
    * ''Search''): a marking that failed in every pass must not keep them from running. What is caught is what the
    * loop's own handler catches of a step (EpochMaintenance): an error of the unit's effect; a cancellation and a
    * fatal error are not. */
  private def markSuperseded: IO[Unit] = {
    def logged(rows: Int): IO[Unit] = IO.whenA(rows>0)(IO(logger.info(s"superseded revisions marked rows=$rows")))
    def units(left: Int,rows: Int): IO[Unit] =
      if(left==0) logged(rows)
      else transaction(SupersededRevisions.mark(_,None,marksPerStatement)).attempt.flatMap {
        case Right(marked) => if(marked==marksPerStatement) units(left-1,rows+marked) else logged(rows+marked)
        case Left(failure) =>
          val error=StorageFailure.reported(failure)
          logged(rows) *> IO(logger.warn(s"marking of superseded revisions failed, left to the next pass: $error"))
      }
    units(markStatementsPerPass,0)
  }

  /** A staged generation whose job ended, was retried as another run or completed elsewhere is marked abandoned under
    * its job row's lock (a retry waits, and its run starts a new generation), then deleted in bounded statements. */
  def sweepStaged: IO[Unit] =
    transaction(PassageStorage.stale).flatMap(_.traverse_(generation => transaction(PassageStorage.abandonIfStale(_,generation)))) *>
      transaction(PassageStorage.abandoned).flatMap(_.traverse_(generation => IO.blocking(PassageStorage.deleteAbandoned(db,generation))))
  /** What a crash left of a switch's retirement (the worker retires right after its switch): replaced lineages (their
    * generations queued, their tag rows), replaced and rebuilt generations, superseded ranges of search rows; each
    * search row goes with its chunk's vector. A retirement of search rows whose unit passed a chunk over (a row that
    * another transaction held) stays queued, and the next pass takes it up from its row. So does one whose unit met
    * chunks that a staged or a published generation holds (`PassageStorage.unserve`): no writer of this release queues
    * such a retirement, the unit changed nothing of those chunks, and the pass says so in one warning line for the
    * retirement (`PassageStorage.warn`: its key and the number of the chunks that the unit met) and goes on
    * to the next. The line comes again with every pass until the queued row is looked at. Then the
    * embedding parts of ended runs, whichever way their runs ended. */
  def retire: IO[Unit] =
    transaction(PassageStorage.retiringLineages(_,None)).flatMap(_.traverse_(lineage => IO.blocking(PassageStorage.retireLineage(db,lineage)))) *>
      transaction(PassageStorage.retiring(_,None)).flatMap(_.traverse_(generation => IO.blocking(PassageStorage.retire(db,generation)).flatMap(warn))) *>
      transaction(PassageStorage.retiringRanges(_,None)).flatMap(_.traverse_((origin,lo) => IO.blocking(PassageStorage.retireRange(db,origin,lo)).flatMap(warn))) *>
      eraseVectors *>
      removeEndedParts
  def collectIndex: IO[Unit] = PiecesSweep.beforeCollection(indexSweep.run(logger),indexCollection.run(logger))

  private def warn(kept: Option[PassageStorage.Kept]): IO[Unit] = kept.traverse_(value => IO(PassageStorage.warn(logger,value,None)))
  /** The vectors of the spaces of the form `text` to which no reference is left
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R19, SV.R20): the first work of `deletePurged`,
    * and in `retire` after the three retirements, whose units have just queued the keys of the references they
    * deleted, and before the embedding parts. For each space that has rows in the queue, and each owner of them, in
    * their order: erasing units ([[TextVectorErasure.unit]]), each a transaction of its own, one after another,
    * until one takes fewer rows of the queue than `vectorsPerStatement` (the owner has none left that it could see)
    * or is not granted the owner's lock within `vectorLockWait`: that owner is passed over, its rows stay queued,
    * and the call goes on with the next owner; this call's other place in the pass, and every later pass, asks for
    * the owner again. A unit that fails has changed nothing: it fails the step, and is not made again within the
    * call. A call that erased or kept a vector, or passed an owner over, logs one line of counts for the space, also
    * when a later unit of the space failed. */
  private def eraseVectors: IO[Unit] = {
    final case class Counts(owners: Int,erased: Int,referred: Int,passedOver: Int)
    def logged(space: String,counts: Counts): IO[Unit] = IO.whenA(counts.erased>0 || counts.referred>0 || counts.passedOver>0)(
      IO(logger.info(s"text vectors erased space=$space owners=${counts.owners} erased=${counts.erased} referred=${counts.referred} passedOver=${counts.passedOver}")))
    /** The units of the owner `owner`, one after another, and the call's counts with that owner among them.
      * `before` are the counts of the owners before it; `erased` and `referred` are what the units of this owner
      * that have committed did, and `committed` whether one has. A unit that fails leaves the line of what the call
      * did until then and fails the call: the line counts this owner, with its committed units' work, where a unit
      * of it had committed, and counts neither where its first unit failed. */
    def units(space: String,owner: String,before: Counts,committed: Boolean,erased: Int,referred: Int): IO[Counts] = {
      def among(passedOver: Boolean): Counts = Counts(before.owners+1,before.erased+erased,before.referred+referred,before.passedOver+(if(passedOver) 1 else 0))
      transaction(TextVectorErasure.unit(_,space,owner,vectorsPerStatement,vectorLockWait))
        .handleErrorWith(failure => logged(space,if(committed) among(false) else before) *> IO.raiseError(failure)).flatMap {
          case TextVectorErasure.PassedOver => IO.pure(among(true))
          case TextVectorErasure.Taken(queued,gone,kept) =>
            if(queued==vectorsPerStatement) units(space,owner,before,true,erased+gone,referred+kept)
            else IO.pure(Counts(before.owners+1,before.erased+erased+gone,before.referred+referred+kept,before.passedOver))
        }
    }
    def owners(space: String,left: List[String],counts: Counts): IO[Unit] = left match {
      case Nil => logged(space,counts)
      case owner::rest => units(space,owner,counts,false,0,0).flatMap(owners(space,rest,_))
    }
    transaction(TextVectorErasure.queued).flatMap { pairs =>
      pairs.map(_._1).distinct.traverse_(space => owners(space,pairs.collect { case (`space`,owner) => owner },Counts(0,0,0,0)))
    }
  }
  /** The embedding parts of every ended run, the last work of a pass's last step (a failure of it keeps no other step
    * from running): removal units (`IndexCheckpoints.removeEnded`) one after another, at most `statementsPerPass` of
    * them, until one removes fewer parts than `partsPerStatement` (none are left, or it passed some over); the next
    * pass goes on. A unit that fails changed nothing: it fails the step and is not made again within the pass. What
    * the pass removed is logged in one line, also when a later unit of it failed. */
  private def removeEndedParts: IO[Unit] = {
    def logged(parts: Int,references: Int): IO[Unit] = IO.whenA(parts>0)(IO(logger.info(s"embedding parts removed parts=$parts references=$references")))
    def units(left: Int,parts: Int,references: Int): IO[Unit] =
      if(left==0) logged(parts,references)
      else transaction(IndexCheckpoints.removeEnded(_,None,partsPerStatement)).handleErrorWith(failure => logged(parts,references) *> IO.raiseError(failure)).flatMap { removed =>
        if(removed.parts==partsPerStatement) units(left-1,parts+removed.parts,references+removed.references) else logged(parts+removed.parts,references+removed.references)
      }
    units(statementsPerPass,0,0)
  }

  /** The erasure, then the purged sources' epochs. The epochs are deleted whether or not the erasure failed, and the
    * step then fails with the erasure's failure, or with the deletion's own where that failed
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, section 17, A18). */
  def deletePurged: IO[Unit] = eraseVectors.attempt.flatMap(erased =>
    fileCleanup.fold(deleteNativePurged)(_.deletePurged(deleteEpoch)) *> IO.fromEither(erased))
  private def deleteNativePurged: IO[Unit] = transaction { c =>
    // Keep epoch-first relation admission while refusing even a bound legacy tombstone with no epoch.
    Sql.rows(c,"""SELECT e.id,s.owner,s.source_key,f.binding FROM ch_epochs e RIGHT JOIN ch_sources s ON s.id=e.session_id
      LEFT JOIN ch_file_sources f ON f.source=s.id WHERE s.tombstone AND (e.id IS NOT NULL OR f.source IS NOT NULL)
      ORDER BY e.id""") { r =>
      PostgresFileRows.requireBinding(PostgresFileRows.decodeBinding(r.getBytes(4)),None)
      Option(r.getObject(1,classOf[UUID])).map((_,r.getString(2),r.getString(3)))
    }.flatten
  }.flatMap(_.traverse_(deleteEpoch))
  /** Purge deleted the source's revisions, so the delete guard allows every row. Each statement runs under the source's
    * ingest lock, and the epoch is skipped for this pass while an ingest holds it (one that started before the purge and
    * still writes into the epoch fails at its switch). */
  private def deleteEpoch(epoch: UUID,owner: String,key: String): IO[Unit] = repeatWhile(transaction { c =>
    PostgresMaintenance.ingestLock(c,owner,key) && {
      val deleted=PostgresMaintenance.deleteRows(c,epoch,PostgresMaintenance.Floors.all)
      if(!deleted) Sql.exec(c,"DELETE FROM ch_epochs WHERE id=?",epoch)
      deleted
    }
  })

  def sweepUploads: IO[Unit] = fileCleanup.fold(sweepNativeUploads)(_.sweepUploads) *> deleteRetired *> fileCleanup.traverse_(_.reclaimUnnamed)
  private def sweepNativeUploads: IO[Unit] =
    transaction(c => Sql.rows(c,"SELECT id,owner,source_key FROM ch_uploads WHERE (phase='Open' AND expires_at<=clock_timestamp()) OR (phase<>'Open' AND NOT cleaned) ORDER BY id")(r => (r.getObject(1,classOf[UUID]),r.getString(2),r.getString(3))))
      .flatMap(_.traverse_ { case (id,owner,key) => repeatWhile(transaction(c => PostgresMaintenance.ingestLock(c,owner,key) && PostgresUploads.sweep(c,id))) })
  /** Ended attempts past the retention: their part receipts and pending parents first, then the attempts that have none
    * left, each statement bounded (one attempt may have thousands of receipts). Committed attempts are never retired. */
  private def deleteRetired: IO[Unit] = {
    val old="u.cleaned AND u.phase IN('Aborted','Expired','Failed') AND u.terminal_at<clock_timestamp()-?::bigint*interval '1 second'"
    val chosen=files.fold("u.files_binding IS NULL")(_ => "u.files_binding IS NOT DISTINCT FROM decode(?,'hex')")
    val args=Seq[Sql.Param](Uploads.retention.toSeconds) ++ files.map(_.selected.tag)
    val retired=s"$old AND ($chosen)"
    val bound=transaction(c => PostgresFileRows.requireMeta(Sql.one(c,
      s"SELECT NOT EXISTS(SELECT 1 FROM ch_uploads u WHERE $old AND NOT ($chosen))",args*)(_.getBoolean(1)).contains(true),"upload file root mismatch"))
    def drain(table: String,key: String): IO[Unit] = repeatWhile(transaction(c =>
      Sql.exec(c,s"DELETE FROM $table t USING (SELECT r.upload,r.$key FROM $table r JOIN ch_uploads u ON u.id=r.upload WHERE $retired LIMIT $rowsPerStatement) x WHERE t.upload=x.upload AND t.$key=x.$key",args*)==rowsPerStatement))
    bound *> drain("ch_upload_parts","ordinal") *> drain("ch_upload_parents","parent_key") *> repeatWhile(transaction(c =>
      Sql.exec(c,s"""DELETE FROM ch_uploads WHERE id IN(SELECT u.id FROM ch_uploads u WHERE $retired AND NOT EXISTS(SELECT 1 FROM ch_upload_parts p WHERE p.upload=u.id)
        AND NOT EXISTS(SELECT 1 FROM ch_upload_parents p WHERE p.upload=u.id) LIMIT $rowsPerStatement)""",args*)==rowsPerStatement))
  }
}
object PostgresMaintenance {
  private[chronicle] def external(db: Database,logger: logstage.IzLogger,clock: Clock,files: PostgresFileWrites.Staging,armUnnamedReclaim: Boolean): PostgresMaintenance =
    new PostgresMaintenance(db,logger,partsPerStatement,statementsPerPass,TextVectorErasure.vectorsPerStatement,TextVectorErasure.vectorLockWait,
      rowsPerStatement,markStatementsPerPass,collection(db.searchUnits,PiecesCollection.stepsPerNamespace,clock),sweep(db,db.searchUnits,PiecesSweep.attemptsPerPass),Some(files),armUnnamedReclaim)

  private[chronicle] def sweep(db: Database,units: PostgresSearchUnits,budget: Int): PiecesSweep =
    new PiecesSweep(new PostgresPiecesSweep(db,units),budget)

  private[chronicle] def collection(seam: PostgresSearchUnits,steps: Int,clock: Clock): PiecesCollection =
    new PiecesCollection(steps,clock,ns => IO.blocking(seam.collectIndexStep(ns)),ns => IO.blocking(seam.collectionBacklog(ns)))
  /** Rows per statement: 10,000 fragment candidates take ≈ 114 ms and 45 MB of WAL on the archive copy. */
  val rowsPerStatement = 10000
  /** Embedding parts per removal statement. A part of 16 vectors of 768 components is about 170 KB as stored, out of
    * line in about 21 pages, each of which its removal changes once. Measured on the on-demand harness's cluster
    * (`full_page_writes` on) right after a checkpoint, so that every changed page is written whole: a statement of 256
    * such parts takes 0.1 to 0.3 s and writes 46 MB of WAL, about what `rowsPerStatement` is measured at; 0.5 to 0.7 s
    * and 55 MB where the values are stored with lz4, which packs them less. */
  val partsPerStatement = 256
  /** Removal statements per pass: with a pass a minute, at most about 0.4 GB of WAL a minute. */
  val statementsPerPass = 8
  /** Marking statements per pass, each of at most [[rowsPerStatement]] rows ([[SupersededRevisions]]): a pass marks
    * at most 80,000 rows. A mark is a new version of its row and an entry for it in each index of the table that
    * holds marked rows. Measured on a scratch archive of the shape of production's table of revisions (115,161 rows
    * of about 1,150 bytes, 90,328 of them to mark; lz4-compressed page images, right after a checkpoint; the unit's
    * measurement of 2026-12-10): a statement of 10,000 marks took 0.3 to 0.5 s and wrote 21 to 26 MB of WAL, a
    * pass of 8 such statements 3.2 s and 181 MB: with a pass a minute, about 0.2 GB of WAL a minute while an
    * archive's first marking lasts, two passes there. */
  val markStatementsPerPass = 8
  /** The epoch row tables with their keys besides the epoch, the first key being the one ordered along the epoch. */
  private val rowTables = List("ch_epoch_fragments"->List("position","part"),"ch_epoch_records"->List("record_index","record_key"),"ch_epoch_raw"->List("byte_offset"),"ch_epoch_messages"->List("position"))
  /** The first message position, raw byte offset and record index of rows to delete: rows below them stay. */
  final case class Floors(messages: Int,rawBytes: Long,records: Int)
  object Floors {
    val all: Floors = Floors(0,0L,0)
    /** Every row beyond the counts of the epoch's committed revisions (all rows of an epoch without one). */
    def staged(c: java.sql.Connection,epoch: UUID): Floors =
      Sql.one(c,"SELECT coalesce(max(message_count),0),coalesce(max(raw_bytes),0),coalesce(max(record_count),0) FROM ch_revisions WHERE epoch=?",epoch)(r => Floors(r.getInt(1),r.getLong(2),r.getInt(3))).get
  }
  /** Deletes at most `rowsPerStatement` rows of `epoch` at or beyond `floors` from the first row table that has any;
    * false when none was left. */
  private[chronicle] def deleteRows(c: java.sql.Connection,epoch: UUID,floors: Floors): Boolean =
    rowTables.iterator.map { case (table,keys) =>
      val on=keys.map(k => s"t.$k=x.$k").mkString(" AND ")
      val floor: Sql.Param=table match { case "ch_epoch_raw" => floors.rawBytes; case "ch_epoch_records" => floors.records; case _ => floors.messages }
      Sql.exec(c,s"DELETE FROM $table t USING (SELECT ${keys.mkString(",")} FROM $table WHERE epoch=? AND ${keys.head}>=? LIMIT $rowsPerStatement) x WHERE t.epoch=? AND $on",epoch,floor,epoch)
    }.exists(_>0)
  /** The ingest lock of a source if no writer holds it (this transaction's, until it ends). */
  private[chronicle] def ingestLock(c: java.sql.Connection,owner: String,key: String): Boolean =
    Sql.one(c,"SELECT pg_try_advisory_xact_lock(hashtextextended(?,0))",s"ingest:$owner:$key")(_.getBoolean(1)).contains(true)
}

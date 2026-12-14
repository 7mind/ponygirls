package chronicle.storage.clickhouse

import chronicle.{EmbeddingLedger, IndexProfile, IndexProfileCatalog, StorageFailure}
import chronicle.storage.transfer.{Backend, NativeHead, Reservation, TargetId, TransferFailure}
import chronicle.storage.transfer.Manifest.Placement
import java.util.UUID
import ponygirls.clickhouse.{Answer, ClickHouseClient, ClickHouseFailure, KeyRange, Parameter, Payload, ReadLimits, ReadView, Statement,
  RuntimeInventory as Physical}
import ponygirls.retrieval.AdoptedManifest
import ponygirls.retrieval.clickhouse.{ClickHouseManifestHistory, ClickHouseManifestLedger}

/** What the checked reopen of a completed Store import reads from the database itself, with no input of the
  * deployment: the reading of the one completed import ([[Facts]]), and the registry check against the profiles of a
  * trusted configuration. Nothing here writes. Every refusal is [[ClickHouseImportedStoreStart.Refused]].
  *
  * '''Reads''' (each states its prefix; the engine reads the remainder of a key prefix and whole granules):
  *  - one statement of three point keys: `ch.transfer.state`/`archive`, `ch.transfer.verified`/`archive` and
  *    `ch.transfer.complete`/`archive`, then the point key of a negative decision under the reservation's own id;
  *  - the seven filesystem kinds, each by the prefix "" and one row (a granule each), asked only after the
  *    reservation was read as a Store placement: nothing of a disk is touched, and no scan decides a placement;
  *  - the ledger: its namespace prefix, last row, and that row's exact key;
  *  - the physical commit of each event row (point reads of `control`) and the newest version of the serving
  *    reservation under its exact (kind, key), `ORDER BY seq DESC LIMIT 2` (two versions at the most).
  *
  * '''Stated limit.''' A consistent rewrite of all of this evidence (the events, the serving reservation's commit
  * metadata, the journal, the ledger) that is already stable before the first observation cannot be detected here:
  * it is a database with another history. */
private[clickhouse] object ClickHouseImportedStoreEvidence {
  import ChronicleKinds.{FileObject, FileObserved, FileOrphan, FileOwned, FileRoot, FileSpan, UploadFileProof}
  import ClickHouseImportedStoreStart.{Reason, Refused}
  import ClickHouseTransferRows.{Archive, CompleteAt, CompleteEvent, Serving, State, VerifiedEvent}
  import ClickHouseTransferRows.given

  /** One completed import and none of its later life: the head of the log, and everything an ordinary writer may
    * legitimately change after the completion, are not in it. */
  final case class Facts(database: String, identity: UUID, reservation: Reservation, retirement: UUID, readHead: NativeHead,
    verified: Physical.Commit, complete: Physical.Commit, place: Long, adoption: AdoptedManifest) {
    override def toString: String = "Facts(<opaque>)"
  }

  private val FilesystemKinds: Set[String] = Set(FileRoot, FileObject, FileSpan, FileOwned, FileObserved, FileOrphan, UploadFileProof).map(_.name)
  /** The reply of the serving-commit read is two rows of about 100 bytes: `ClickHouseSuccessorRoot` measured the same
    * statement, 16,226 rows (two granules, 183 KB) read for a two-row reply beside 20,000 neighbouring keys. */
  private val ServingCommitAnswer = 4096L
  private val LedgerAnswer = 1L << 20
  private val ledger = new ClickHouseManifestLedger(EmbeddingLedger.namespace)

  private def refuse(reason: Reason, detail: String): Nothing = throw Refused(reason, detail)

  /** The reading of the completed import in `view`'s state, or a typed refusal. Order: what the store is (an import at
    * all, Store placement, serving), then the evidence of its completion, then the adoption. */
  def facts(view: ReadView, native: Physical, client: ClickHouseClient, database: String, identity: UUID): Facts = {
    val target = TargetId(identity, database, Backend.ClickHouse)
    val rows = view.getAll(Vector(State -> Archive, VerifiedEvent -> Archive, CompleteEvent -> Archive), Nil).rows
    val stateRow = rows(0).getOrElse(refuse(Reason.NotImported, "no reservation"))
    val reservation = try ClickHouseTransferRows.reservation(stateRow) catch { case _: TransferFailure => refuse(Reason.Evidence, "reservation") }
    reservation.placement match {
      case Placement.Store => ()
      case _: Placement.Files => refuse(Reason.Placement, "a Files reservation")
    }
    // Placement is known from the reservation alone. Only now are the filesystem kinds asked, one granule each.
    if (view.hasAnyKind(FilesystemKinds)) refuse(Reason.Placement, "a file root or file residue")
    if (stateRow.columns.s1 != Serving) refuse(Reason.Standing, "a reservation that is not serving")
    val disabled = try ClickHouseTransferRows.negative(view, reservation.id).nonEmpty catch { case _: TransferFailure => refuse(Reason.Evidence, "negative decision") }
    if (disabled) refuse(Reason.Standing, "a negative decision")
    if (reservation.target != target) refuse(Reason.Evidence, "the reservation's target is another database")
    if (stateRow != ClickHouseTransferRows.state(reservation, serving = true)) refuse(Reason.Evidence, "the serving row is not the reservation's")
    val verifiedRow = rows(1).getOrElse(refuse(Reason.Evidence, "no verified event"))
    val completeRow = rows(2).getOrElse(refuse(Reason.Evidence, "no complete event"))
    val done = try ClickHouseTransferRows.unpack[CompleteAt](completeRow.body) catch { case _: TransferFailure => refuse(Reason.Evidence, "complete event") }
    if (done.handoff.nonEmpty) refuse(Reason.Placement, "a hand-off")
    val read = try ClickHouseTransferRows.readbackHead(verifiedRow) catch { case _: TransferFailure => refuse(Reason.Evidence, "verified event") }
    val (verified, complete) = try { (native.event(VerifiedEvent, Archive, view.head), native.event(CompleteEvent, Archive, view.head)) } catch {
      case failure: ClickHouseFailure if failure.kind == ClickHouseFailure.Kind.Layout => refuse(Reason.Evidence, "an event row that is not exactly one")
    }
    // Verify wrote at the slot after the head that was read back, and Complete at the slot after the Verified event;
    // today's head may be later: an ordinary writer's blocks follow the completion.
    if (read.target != target || read.token.isEmpty || read.generation <= 0L || read.generation + 1L != verified.sequence ||
        verified.sequence + 1L != complete.sequence || complete.sequence > view.head) refuse(Reason.Evidence, "the chain of the read-back, verified and complete blocks")
    servingCommit(client, view.head, complete)
    val adoption = adopted(view)
    Facts(database, identity, reservation, done.retirement, read, verified, complete, adoption._1, adoption._2)
  }

  /** The newest version of the serving reservation at `at` is the block of the Complete event: its sequence and commit
    * id. Prefix: the exact (kind, key); `ORDER BY seq DESC LIMIT 2` refuses a tied or a tombstoned newest version.
    * As `ClickHouseSuccessorRoot.requireServingCommit`: a version of the key after the completion is not the
    * completion's, and only the first of the key's versions at the Complete event's slot is. */
  private def servingCommit(client: ClickHouseClient, at: Long, event: Physical.Commit): Unit = {
    val query = Statement("""SELECT seq, commit_id, deleted, s1 FROM control
      WHERE kind = {k:String} AND key = {v:String} AND seq <= {h:UInt64}
      ORDER BY seq DESC LIMIT 2 FORMAT JSONEachRow""",
      List("k" -> Parameter.Text(State), "v" -> Parameter.Text(Archive), "h" -> Parameter.Whole(at)), Nil, Payload.Alone)
    client.bounded(query, ServingCommitAnswer) { row =>
      val seq = row.whole("seq")
      seq -> (seq == event.sequence && row.text("commit_id") == event.id && row.whole("deleted") == 0L && row.text("s1") == Serving)
    } match {
      case Answer.Done((seq, true) +: older) if older.forall(_._1 < seq) => ()
      case Answer.Done(_) => refuse(Reason.Evidence, "the serving reservation is not the block of the complete event")
      case Answer.Beyond => refuse(Reason.Limit, "the serving reservation's witness is beyond its bound")
      case _ => throw ClickHouseFailure(ClickHouseFailure.Kind.Unavailable)
    }
  }

  /** The ledger's last adoption and its place, read as the ledger reads it and again by its exact key. Prefix: the
    * namespace's adoptions, one row, reversed; then the one key. */
  private def adopted(view: ReadView): (Long, AdoptedManifest) = try {
    val namespace = EmbeddingLedger.namespace
    val prefix = ClickHouseManifestHistory.nativeKey(namespace, 1L).dropRight(ClickHouseManifestLedger.PlaceDigits)
    val current = ledger.current(view).getOrElse(refuse(Reason.Adoption, "no adoption"))
    val last = view.range(KeyRange(ClickHouseManifestLedger.Kind, prefix, None, 1, reverse = true))
    val place = last.headOption.flatMap(row => row.key.drop(prefix.length).toLongOption).getOrElse(refuse(Reason.Adoption, "no place"))
    val entry = ClickHouseManifestHistory.get(view, namespace, place, LedgerAnswer).getOrElse(refuse(Reason.Adoption, "no entry at the place"))
    if (entry.place != place || entry.adoption != current) refuse(Reason.Adoption, "the last adoption is not its entry")
    place -> current
  } catch {
    case error: IllegalStateException if Option(error.getMessage).exists(message => message.startsWith("retrieval invariant") || message.startsWith("invalid manifest ledger") || message.startsWith("nonconsecutive")) =>
      refuse(Reason.Adoption, "a ledger row that the ledger did not write")
    case _: ClickHouseManifestHistory.Limit => refuse(Reason.Limit, "the adoption's row is beyond its bound")
  }

  /** The configured profiles are registered, space and profile, as the configuration describes them. Reads: the
    * registry's point keys, 256 at the most in one statement. */
  def registry(view: ReadView, catalog: IndexProfileCatalog): Unit = {
    val keys = ChronicleRegistry.keys(catalog.profiles)
    val rows = keys.grouped(ReadLimits.MaxKeys).flatMap(batch => view.getAll(batch, Nil).rows).toVector
    val held = keys.zip(rows).collect { case (key, Some(row)) => key -> row }.toMap
    def same(work: => Boolean): Boolean = try work catch { case failure: StorageFailure if StorageFailure.code(failure).contains("stored-row") => false }
    def registered(profile: IndexProfile): Boolean = {
      val space = held.get(SpaceRow.kind.name -> SpaceRow.kind.key(profile.embedding.id))
      val index = held.get(ProfileRow.kind.name -> ProfileRow.kind.key(profile.profile))
      space.exists(row => same(SpaceRow.same(row, profile))) && index.exists(row => same(ProfileRow.same(row, profile)))
    }
    if (!catalog.profiles.forall(registered)) refuse(Reason.Registry, "a configured profile or space is not registered as configured")
  }

  /** The exact reservation that Complete recorded is the trusted bindings' (never taken from the row being checked):
    * the layout the source ended at, the Store placement, the account key, the deployment, the adoption and the policy. */
  def bound(reservation: Reservation, expected: chronicle.PostgresTransferFence.Bindings): Unit = {
    val header = reservation.frozen.header
    val agreed = header.sourceLayout == chronicle.PostgresLifecycle.searchFillSchema._2 && header.placement == Placement.Store &&
      reservation.frozen.request.placement == Placement.Store && header.freeze == reservation.id.value &&
      header.accountKeyIdentity == expected.accountKeyIdentity && header.deployment == expected.deployment &&
      header.adoption == expected.adoption && header.policy == expected.policy
    if (!agreed) refuse(Reason.Declaration, "the reservation's header is not the trusted deployment's")
  }
}

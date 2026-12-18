package manure

import izumi.functional.bio.{Error2,F}
import ponygirls.storage.StorageFailureClass

trait DomainClock:
  def now: Double
object SystemDomainClock extends DomainClock:
  def now: Double = System.currentTimeMillis().toDouble / 1000.0
trait Faults:
  def apply(window: String): Unit
object NoFaults extends Faults:
  def apply(window: String): Unit = ()

private[manure] trait ArtifactService[F[+_,+_]]:
  def initialize(): F[ArtifactFailure,Int]
  def init(identity: Identity,request: InitUpload): F[ArtifactFailure,Initialized]
  def info(identity: Identity,id: String,includeExpired: Boolean = false): F[ArtifactFailure,Artifact]
  def downloadable(identity: Identity,id: String): F[ArtifactFailure,Artifact]
  def snapshot(identity: Identity,after: Option[String],limit: Int): F[ArtifactFailure,Vector[Artifact]]
  def catalogue(identity: Identity,selection: CataloguePolicy.Selection): F[ArtifactFailure,Vector[Artifact]]
  def patch(identity: Identity,id: String,patch: ArtifactPatch): F[ArtifactFailure,Initialized]
  def rotate(identity: Identity,id: String): F[ArtifactFailure,String]
  def externalPassword(identity: Identity,id: String): F[ArtifactFailure,Option[String]]
  def delete(identity: Identity,id: String): F[ArtifactFailure,Unit]
  def status(identity: Identity,id: String): F[ArtifactFailure,UploadProgress]
  def putChunk(identity: Identity,id: String,path: String,offset: Long,bytes: Array[Byte],sha: String): F[ArtifactFailure,Long]
  def finish(identity: Identity,id: String): F[ArtifactFailure,Artifact]
  def reconcile(): F[ArtifactFailure,Int]
  def sweep(): F[ArtifactFailure,Int]
  def createGrant(identity: Identity,id: String): F[ArtifactFailure,String]
  def redeem(id: String,value: String): F[ArtifactFailure,(String,Double)]
  def unlock(id: String,password: String): F[ArtifactFailure,(String,Double)]
  def logout(identity: Identity): F[ArtifactFailure,Unit]
  def logoutContent(value: String): F[ArtifactFailure,Unit]
  def externalInfo(id: String): F[ArtifactFailure,Artifact]
  def contentInfo(id: String,grant: Option[String],password: Option[String],identity: Option[Identity]): F[ArtifactFailure,Artifact]
  /** Register the open file with its owner before the unit can fail or release the gate. */
  def openContent(id: String,path: String,grant: Option[String],password: Option[String],identity: Option[Identity])
    (own: OpenedPayload => Unit): F[ArtifactFailure,(Artifact,OpenedPayload)]
  def values(identity: Identity,id: String): F[ArtifactFailure,ArtifactValues]
  def contentValues(id: String,grant: Option[String],password: Option[String]): F[ArtifactFailure,ArtifactValues]
  def setEditable(identity: Identity,id: String,editable: Boolean): F[ArtifactFailure,ArtifactValues]
  def putValues(identity: Identity,id: String,change: ValueChange): F[ArtifactFailure,ArtifactValues]
  def putContentValues(id: String,grant: Option[String],password: Option[String],change: ValueChange): F[ArtifactFailure,ArtifactValues]
  def edits(identity: Identity,id: String,before: Option[Long],limit: Int): F[ArtifactFailure,(Vector[Edit],Option[Long])]

private[manure] object ArtifactService:
  /** One physical-root owner, one gate of the process with two sides ([[Gate]]). The store additionally orders the
    * units of work that may write (reservations, receipts, accounts: [[Metadata]]), which is no claim of multi-host
    * payload support. The gate's mutating side spans the units of a publication and the file work between them; its
    * resource and the validated root lease outlive every unit of work.
    */
  final class Impl[F[+_,+_]: Error2](metadata: ArtifactUnits[F],payloads: Payloads,limits: Limits,
    clock: DomainClock,auth: ArtifactSecurity,lease: ArtifactLease[F],gate: ArtifactGate[F],faults: Faults,failures: ArtifactFailures[F])
    extends ArtifactService[F]:
    import gate.{reading,mutating}
    import lease.blocking

    /** A preflight outside the unit, still inside the mutating gate. Inside a transaction the
      * same synchronous rules must abort it, not return a successful value containing a refusal. */
    private def preflight[A](check: => A): F[DomainError,A] = F.fromEither {
      try Right(check) catch case refused: DomainError => Left(refused)
    }
    /** A unit of work that judges a credential and writes nothing: one that only reads, and again as one that may
      * write when it finds the declared directory changed ([[DirectoryRetry]]). */
    private def read[A](work: MetadataReads => A): F[ArtifactFailure,A] =
      DirectoryRetry.read[F,ArtifactFailure,A](metadata.authorizedRead(work))(metadata.transaction(work))
    private def get(tx: MetadataReads, id: String): Artifact =
      Require(id.matches("[0-9a-f]{32}"), "not-found")
      tx.artifact(id).getOrElse(throw DomainError("not-found"))
    private def live(tx: MetadataReads, id: String): Artifact =
      val a = get(tx,id); a.requireLive(clock.now); a
    private def owned(tx: MetadataReads, user: String, id: String): Artifact =
      val a = live(tx,id); a.requireOwner(user); a
    private def checkStoredReceipts(tx: MetadataReads,a: Artifact,additional: Int): Unit =
      metadata.uploadReceiptCapacity.foreach { capacity =>
        Require(tx.receiptCount(a) <= capacity - additional, RestartUploadRequired)
      }
    private def checkRecoveryCapacity(a: Artifact): F[ArtifactFailure,Unit] =
      if metadata.uploadReceiptCapacity.isEmpty then F.unit
      else metadata.read(tx => checkStoredReceipts(tx,a,0))
    /** A start's recovery: the root's own directories, then [[reconcile]], whose answer it hands on. */
    def initialize(): F[ArtifactFailure,Int] = blocking(payloads.initialize()) *> reconcile()
    def init(identity: Identity, request: InitUpload): F[ArtifactFailure,Initialized] = mutating {
      preflight {
        UploadRules.name(request.name); UploadRules.ttl(request.expiresInSeconds)
        MetadataRules.validate(request.tags,request.hostname,request.projectPath)
        Manifest.validate(request.files,request.kind,limits)
      }.flatMap { total =>
        val password = if request.visibility == Visibility.External then Some(auth.token()) else None
        val now = clock.now
        val expiry = request.expiresInSeconds.map(now + _.toDouble)
        val a = Artifact(auth.artifactId(),request.name,request.kind,request.visibility,
          identity.userId,identity.tokenId,Exact.displayTime(math.floor(now)),math.floor(now),
          expiry.map(Exact.displayTime),expiry,UploadState.Uploading,total,request.files.size,total,
          password.map(SecretCodec.sha256),now,Manifest.encode(request.files),request.tags,request.hostname,request.projectPath)
        metadata.transaction { tx =>
          Require(auth.live(tx,identity), "unauthorized")
          Require(total <= limits.storageQuotaBytes - tx.reservation, "quota-exceeded")
          Require(tx.sessions(None) < limits.maxSessionsGlobal && tx.sessions(Some(identity.userId)) < limits.maxSessionsPerUser, "session-limit")
          payloads.stage(a); payloads.sidecar(a); faults("before_init_commit"); tx.put(a)
          tx.putExternalPassword(a.id,password.map(ExternalPasswordSecret.apply))
        }.as(Initialized(a,password))
        // Do not unlink on an uncertain PG commit response: committed state may own
        // these bytes. Startup/sweep cleans only freshly revalidated orphan trees.
      }
    }
    def info(identity: Identity,id: String, includeExpired: Boolean): F[ArtifactFailure,Artifact] = reading {
      read { tx =>
        Require(auth.live(tx,identity), "unauthorized")
        val a = get(tx,id); if !includeExpired then a.requireLive(clock.now); a
      }
    }
    /** The artifact of a management download: the credential, then an existing, unexpired and ready artifact, in one
      * transaction. `info` followed by the management leg of `contentInfo` answers the same, each in its own. */
    def downloadable(identity: Identity,id: String): F[ArtifactFailure,Artifact] = reading {
      read { tx =>
        Require(auth.live(tx,identity), "unauthorized")
        val a = live(tx,id)
        Require(a.state == UploadState.Ready, "not-found")
        a
      }
    }
    def snapshot(identity: Identity, after: Option[String], limit: Int): F[ArtifactFailure,Vector[Artifact]] = read { tx =>
      Require(auth.live(tx,identity), "unauthorized"); tx.artifacts(after,limit)
    }
    def catalogue(identity: Identity, selection: CataloguePolicy.Selection): F[ArtifactFailure,Vector[Artifact]] = read { tx =>
      Require(auth.live(tx,identity), "unauthorized"); tx.catalogue(selection)
    }
    /** Asks the store again for what an operation left to remove, a unit of work each, while it answers that more is
      * left ([[MetadataTxn.delete]], "In parts"). The operation it follows stands whatever happens here: a failure
      * of the store ends the asking with one line ([[LaterParts]]), and what is left leaves with the grants' sweep
      * when it expires; any other failure is raised. */
    private def remaining(operation: String,part: MetadataTxn => Boolean): F[ArtifactFailure,Unit] = metadata.transaction(part).attempt.flatMap {
      case Right(true) => remaining(operation,part)
      case Right(false) => F.unit
      case Left(error: ArtifactFailure.Store) => failures.report(operation,error)
      case Left(error) => F.fail(error)
    }
    /** A change of the visibility revokes the artifact's grants first, in the unit that changes it. Where the store
      * removes them in parts, a unit ends at the part it removed, with the artifact as it was, and the patch runs
      * again inside the gate: the visibility changes in the unit in which nothing is left to remove, so no grant of the
      * earlier visibility outlives the change. */
    def patch(identity: Identity,id: String, patch: ArtifactPatch): F[ArtifactFailure,Initialized] = mutating {
      def unit: F[ArtifactFailure,Initialized] = metadata.transaction { tx =>
        Require(auth.live(tx,identity), "unauthorized")
        val a = get(tx,id)
        a.requireOwner(identity.userId)
        patch.name.foreach(UploadRules.name)
        val expiry = patch.ttl match
          case TtlPatch.Unchanged => a.expiresAtSeconds
          case TtlPatch.Never => None
          case TtlPatch.After(seconds) => UploadRules.ttl(Some(seconds)); Some(clock.now + seconds)
        val visibility = patch.visibility.getOrElse(a.visibility)
        val password = if visibility == Visibility.External && a.visibility != Visibility.External then Some(auth.token()) else None
        val hash = if visibility != Visibility.External then None else password.map(SecretCodec.sha256).orElse(a.externalPasswordHash)
        val updated = a.copy(name=patch.name.getOrElse(a.name),visibility=visibility,
          expiresAt=expiry.map(Exact.displayTime),expiresAtSeconds=expiry,externalPasswordHash=hash,lastActivityAt=clock.now)
        if visibility != a.visibility && tx.revokeArtifact(id) then None
        else
          tx.put(updated)
          if visibility != Visibility.External then tx.putExternalPassword(id,None)
          else password.foreach(p => tx.putExternalPassword(id,Some(ExternalPasswordSecret(p))))
          Some(Initialized(updated,password))
      }.flatMap(_.fold(unit)(value => F.pure(value)))
      unit
    }
    /** The unit that stores the new password commits whatever is left of the grants: one that is left carries the
      * earlier password's hash and is honoured under no other. What is left is asked for again; the rotation stands
      * whatever comes of that. */
    def rotate(identity: Identity,id: String): F[ArtifactFailure,String] = mutating {
      metadata.transaction { tx =>
        Require(auth.live(tx,identity), "unauthorized")
        val a = get(tx,id)
        Require(a.visibility == Visibility.External, "invalid-visibility")
        val password = auth.token()
        tx.put(a.copy(externalPasswordHash=Some(SecretCodec.sha256(password))))
        tx.putExternalPassword(id,Some(ExternalPasswordSecret(password)))
        (password,tx.revokeArtifact(id))
      }.flatMap((password,more) => (if more then remaining("rotation",_.revokeArtifact(id)) else F.unit).as(password))
    }
    /** Like rotation, available in every state (including expired records) until
      * deletion. This read does not refresh activity, rotate or revoke grants.
      */
    def externalPassword(identity: Identity,id: String): F[ArtifactFailure,Option[String]] = reading {
      read { tx =>
        Require(auth.live(tx,identity), "unauthorized")
        val a = get(tx,id)
        Require(a.visibility == Visibility.External, "invalid-visibility")
        tx.externalPassword(id).map { secret =>
          Require(a.externalPasswordHash.exists(SecretCodec.verify(secret.reveal,_)), "unavailable")
          secret.reveal
        }
      }
    }
    /** The deletion is asked again inside the gate while the store answers that more is left; the files are removed
      * after the unit that removed the artifact. Interrupted between two parts, it leaves the artifact stored, with
      * fewer grants, and is completed when it is made again. */
    def delete(identity: Identity,id: String): F[ArtifactFailure,Unit] = mutating {
      def unit: F[ArtifactFailure,Artifact] = metadata.transaction { tx =>
        Require(auth.live(tx,identity), "unauthorized")
        val a = get(tx,id); (a,tx.delete(id))
      }.flatMap((a,more) => if more then unit else F.pure(a))
      unit.flatMap(a => blocking(payloads.cleanup(a)))
    }
    def status(identity: Identity,id: String): F[ArtifactFailure,UploadProgress] = reading {
      read { tx =>
        Require(auth.live(tx,identity), "unauthorized")
        val a = live(tx,id)
        UploadProgress(id,a.state,a.manifest.filterNot(_.directory).map { e =>
          val ranges = UploadRules.ranges(tx.receipts(id,e.path),e.size)
          FileProgress(e.path,e.size,ranges.map((s,e) => e-s).sum,ranges)
        })
      }
    }
    def putChunk(identity: Identity,id: String,path: String,offset: Long,bytes: Array[Byte],sha: String): F[ArtifactFailure,Long] = mutating {
      preflight {
        Manifest.path(path)
        Require(sha.matches("[a-fA-F0-9]{64}") && SecretCodec.sha256(bytes) == sha.toLowerCase(java.util.Locale.ROOT), "invalid-range")
      } *> metadata.transaction { tx =>
        Require(auth.live(tx,identity), "unauthorized")
        val a = owned(tx,identity.userId,id)
        Require(a.state == UploadState.Uploading, "state-conflict")
        val e = a.manifest.find(e => !e.directory && e.path == path).getOrElse(throw DomainError("not-found"))
        UploadRules.chunk(e.size,offset,bytes.length,limits)
        val receipt = Receipt(id,path,offset,bytes.length,SecretCodec.sha256(bytes))
        val existing = tx.receipts(id,path).find(_.offset == offset)
        existing.foreach(r => Require(r.length == receipt.length && r.sha256 == receipt.sha256, "chunk-conflict"))
        checkStoredReceipts(tx,a,if existing.isEmpty then 1 else 0)
        if !existing.exists(payloads.receiptValid(a,_)) then
          payloads.write(a,path,offset,bytes)
          faults("after_chunk_fsync")
        if existing.isEmpty then tx.putReceipt(receipt)
        tx.put(a.copy(lastActivityAt=clock.now)); faults("before_receipt_commit")
        UploadRules.ranges(tx.receipts(id,path),e.size).map((s,e) => e-s).sum
      } // Acknowledged only after durable transaction COMMIT.
    }
    private def validRange(e: ManifestEntry,r: Receipt): Boolean =
      r.offset >= 0 && r.length > 0 && r.offset <= e.size && r.length <= e.size-r.offset

    private def repairInsideUnit(tx: MetadataTxn,a: Artifact): Unit =
      payloads.stage(a)
      a.manifest.filterNot(_.directory).foreach { e =>
        tx.receipts(a.id,e.path).foreach { r =>
          if !validRange(e,r) || !payloads.receiptValid(a,r) then tx.deleteReceipt(a.id,e.path,r.offset)
        }
        val end = tx.receipts(a.id,e.path).map(r => r.offset+r.length).maxOption.getOrElse(0L)
        payloads.truncateTo(a,e.path,math.min(e.size,end))
      }

    private def verifyBetweenUnits: Boolean = payloads.isInstanceOf[PayloadExecution.VerifyBetweenUnits]
    private def checkPayload(a: Artifact,live: Boolean): F[ArtifactFailure,Boolean] =
      if verifyBetweenUnits then lease.interruptible(_ => payloads.complete(a,live)) else blocking(payloads.complete(a,live))

    private def repair[A](select: MetadataReads => Artifact, checkInsideUnit: Boolean)(commit: (MetadataTxn,Artifact) => A): F[ArtifactFailure,A] =
      if !verifyBetweenUnits then metadata.transaction { tx =>
        val current = select(tx)
        if checkInsideUnit then checkStoredReceipts(tx,current,0)
        repairInsideUnit(tx,current)
        commit(tx,current)
      }
      else
        def receipts(tx: MetadataReads,a: Artifact): Vector[(ManifestEntry,Vector[Receipt])] =
          a.manifest.filterNot(_.directory).map(e => (e,tx.receipts(a.id,e.path)))
        read { tx =>
          val current = select(tx)
          checkStoredReceipts(tx,current,0)
          (current,receipts(tx,current))
        }.flatMap { (snapshot,ranges) =>
          lease.interruptible { checkpoint =>
            payloads.stage(snapshot)
            ranges.flatMap { (e,stored) =>
              val (keep,drop) = stored.partition { r =>
                checkpoint()
                validRange(e,r) && payloads.receiptValid(snapshot,r)
              }
              // As before, shorten only to the last verified range, and force it before committing receipt changes.
              val end = keep.map(r => r.offset+r.length).maxOption.getOrElse(0L)
              payloads.truncateTo(snapshot,e.path,end)
              drop
            }
          }.flatMap { dropped => metadata.transaction { tx =>
            val current = select(tx)
            checkStoredReceipts(tx,current,0)
            Require(current == snapshot && receipts(tx,current) == ranges,"state-conflict")
            dropped.foreach(r => tx.deleteReceipt(current.id,r.path,r.offset))
            commit(tx,current)
          }}
        }
    private def ready(a: Artifact,successfulPublish: Boolean = false): F[ArtifactFailure,Artifact] = metadata.transaction { tx =>
      val current = get(tx,a.id)
      if current.state == UploadState.Ready then
        // For a store with a writer guard the same live tree was verified or published under this gate.
        val verified = if verifyBetweenUnits then current.manifestJson == a.manifestJson else payloads.complete(current,true)
        Require(verified,"unavailable")
      // Only a successful user publish advances activity. A durable P2 mark or
      // startup/crash recovery is not a successful request (§6 activity allowlist).
      val out = current.copy(state=UploadState.Ready,lastActivityAt=if successfulPublish then clock.now else current.lastActivityAt)
      tx.put(out); tx.clearReceipts(a.id); faults("ready_commit"); out
    }.tap(a => blocking(payloads.cleanupStage(a)))
    private def recover(a: Artifact): F[ArtifactFailure,Artifact] =
      checkPayload(a,true).flatMap { completeLive =>
        if completeLive then blocking(payloads.forceLive(a,faults.apply)) *> ready(a)
        else checkPayload(a,false).flatMap { completeStage =>
          if completeStage then blocking(payloads.publish(a,faults.apply)) *> ready(a)
          else repair(tx => get(tx,a.id),checkInsideUnit=false) { (tx,current) =>
            val out = current.copy(state=UploadState.Uploading); tx.put(out); out
          }
        }
      }
    /** A finish that found another publication always refuses. Only a failure of the store
      * ([[LaterParts.ofStore]]; Q354) or its admission ([[ArtifactService.AdmissionRefusals]]; Q373)
      * is handed on instead of a conflict. Neither outcome undoes the recovery's committed work. */
    private def recoverForFinish(a: Artifact): F[ArtifactFailure,Nothing] = failures.observeRecovery(recover(a)).attempt.flatMap {
      case Left(failed: ArtifactFailure.Store) => F.fail(failed)
      case Left(refused: ArtifactFailure.Admission) => F.fail(refused)
      case _ => F.fail(DomainError("state-conflict"))
    }
    /** Publishes an upload whose bytes are all there, and answers the ready artifact; a ready artifact is answered as
      * it is.
      *
      * An artifact found `publishing` is the work of another publication, which a failure or the end of a process left
      * between its two units of work. This finish recovers it and does not answer it. What it answers says what became
      * of the recovery:
      *
      *  - `restart-upload-required` before recovery, if the store cannot clear the existing receipts in one unit.
      *  - `state-conflict` when the recovery succeeded. The conflict is real: this finish found another publication's
      *    work and completed it (or, where no tree of the artifact was whole, took it back to `uploading`). The finish
      *    made again answers the artifact as it is then.
      *  - '''What the recovery failed with, as it was raised''', when the recovery could not be made now
      *    ([[recoverForFinish]]): a failure of the store, of any of its classes or of the failure type the wiring names, and
      *    a refusal of the store's admission. A route answers it `503 unavailable` with `Retry-After` (owner
      *    decisions Q354 and Q373): the store refused, and nothing the caller sent is in conflict with anything.
      *    After it the artifact is `publishing` when the store refused the recovery's unit, and may be `ready` when
      *    the unit committed and its answer was lost (owner decision Q378): the caller cannot tell, and makes the
      *    finish again, which answers the ready artifact or recovers it. Nothing is retried or undone in place. (A
      *    recovery that takes the artifact back to `uploading` leaves it `uploading` behind a lost answer likewise.)
      *  - `state-conflict` when the recovery failed otherwise, with a file error or a refusal that is neither the
      *    store's nor its admission's, as it always did. The artifact is still `publishing`, and what it lacks is not
      *    a later moment; it is `ready` where the file error came after the recovery's unit had committed (the removal
      *    of the stage), and the finish made again answers it.
      */
    def finish(identity: Identity,id: String): F[ArtifactFailure,Artifact] = mutating {
      read { tx =>
        Require(auth.live(tx,identity), "unauthorized")
        val current = owned(tx,identity.userId,id)
        if current.state == UploadState.Publishing then checkStoredReceipts(tx,current,0)
        current
      }.flatMap { a =>
        a.state match
          case UploadState.Ready => F.pure(a)
          case UploadState.Publishing => recoverForFinish(a)
          case UploadState.Uploading =>
            def select(tx: MetadataReads): Artifact =
              Require(auth.live(tx,identity),"unauthorized")
              val current = owned(tx,identity.userId,id)
              if verifyBetweenUnits then Require(current == a,"state-conflict")
              current
            def mark(tx: MetadataTxn,current: Artifact): Either[DomainError,Artifact] =
              val publishing = current.copy(state=UploadState.Publishing)
              tx.put(publishing); faults("publishing_commit"); Right(publishing)
            def incomplete(structured: Boolean): DomainError =
              DomainError(if structured then "hash-mismatch" else "incomplete-upload")
            val outcome = if verifyBetweenUnits then
              checkPayload(a,false).flatMap {
                case true => metadata.transaction { tx =>
                  val current = select(tx)
                  checkStoredReceipts(tx,current,0)
                  mark(tx,current)
                }
                case false => lease.interruptible(_ => payloads.structureComplete(a,false)).flatMap { structured =>
                  // Repair commits before reporting failure, not rolled back by it.
                  repair(select,checkInsideUnit=true)((_,_) => Left(incomplete(structured)): Either[DomainError,Artifact])
                }
              }
            else metadata.transaction { tx =>
              val current = select(tx)
              checkStoredReceipts(tx,current,0)
              if payloads.complete(current,false) then mark(tx,current)
              else
                val code = incomplete(payloads.structureComplete(current,false))
                repairInsideUnit(tx,current); Left(code)
            }
            outcome.flatMap {
              case Left(error) => F.fail(error)
              case Right(publishing) =>
                blocking(faults("after_publishing_commit")) *>
                  blocking(payloads.publish(publishing,faults.apply)) *>
                  blocking(faults("before_ready_commit")) *> ready(publishing,true)
            }
      }
    }
    /** Startup walks bounded keyset batches. A corrupt row/tree is left unserved
      * or resumable; no single bad payload causes a partial ready transition.
      *
      * An artifact whose recovery fails with a file error or a refusal is passed by. So is one whose unit of work the
      * store ended as too long (`unit-too-long`): nothing of that unit exists, the artifact is left as it is, and the
      * start goes on. One upload whose repair does not fit a unit would otherwise end every start here, and the one
      * thing that removes such an upload, the idle sweep, runs only in a service that started. What stays undone for it
      * is this start's check of its receipts against its bytes; a `finish` checks the whole tree in any case. The
      * answer is how many artifacts were passed by for that bound, for the start to say. Every other failure of the
      * store ends the start, as does any failure of a page's read or of the cleaner.
      */
    def reconcile(): F[ArtifactFailure,Int] =
      def batch(after: Option[String],left: Int): F[ArtifactFailure,Int] = metadata.read(_.artifacts(after,limits.sweepBatch)).flatMap { rows =>
        F.traverse(rows) { a => mutating {
          (a.state match
            case UploadState.Publishing => checkRecoveryCapacity(a) *> recover(a).void
            case UploadState.Uploading =>
              checkPayload(a,true).flatMap { completeLive =>
                if completeLive then checkRecoveryCapacity(a) *> blocking(payloads.forceLive(a,faults.apply)) *> ready(a).void
                else repair(tx => get(tx,a.id),checkInsideUnit=true)((_,_) => ())
              }
            case UploadState.Ready => blocking(payloads.cleanupStage(a))
          ).as(0).catchAll {
            case _: ArtifactFailure.File | _: DomainError => F.pure(0)
            case failed: ArtifactFailure.Store if failed.classification.contains(StorageFailureClass.UnitTooLong) => F.pure(1)
            case error => F.fail(error)
          }
        }}.flatMap { passed =>
          val total = left+passed.sum
          if rows.size == limits.sweepBatch then batch(Some(rows.last.id),total) else F.pure(total)
        }
      }
      def finishOrphanScan(): F[ArtifactFailure,Unit] = cleanupOrphans(metadata).catchAll {
        case ArtifactFailure.File(_: PayloadExecution.CleanupIncomplete) => finishOrphanScan()
        case error => F.fail(error)
      }
      batch(None,0).tap(_ => finishOrphanScan())
    /** The cleaner writes nothing to the store and is a unit of work that may write all the same: it removes from the
      * root every tree that no stored artifact names, so it has to be ordered after every unit that could have named
      * one, which a unit that only reads is not promised to be. It asks for the ids and nothing else of the artifacts. */
    private def cleanupOrphans(metadata: ArtifactUnits[F]): F[ArtifactFailure,Unit] = mutating(metadata.transaction { tx =>
      var after: Option[String] = None
      var known = Set.empty[String]
      var more = true
      while more do
        val ids = tx.ids(after,limits.sweepBatch)
        known ++= ids
        more = ids.size == limits.sweepBatch
        after = ids.lastOption
      payloads.cleanupOrphans(known)
    })
    /** On the background admission (restart-robustness spec §5): requests never wait behind it for a connection. A
      * deletion still holds the process exclusion while it waits for its transaction (at most the queue timeout).
      *
      * A pass reads, page by page, the ids that may be due ([[MetadataReads.due]]) and opens a unit of work for each
      * id answered, which reads the artifact again and judges it by this process's clock: an id answered needlessly
      * deletes nothing. A pass deletes what was due when its page was read and still is when its unit judges it. What
      * becomes due during a pass (an expiry that passes after the page) is that pass's or the next's, by what the
      * store answers: a store that answers every id has it judged in that pass, one that answers only what may be due
      * answers it at the next.
      *
      * The unit judges an upload's idleness by its own clock too, also for an upload that received a chunk after its
      * page was read: it is kept while it has not been idle for `incompleteSessionTtl` since that chunk, and deleted in
      * that pass when it has, which takes a pass held up between the page and the unit for longer than the idle time.
      *
      * An expired artifact is deleted whatever its state, as it always was; one that is idle only while it is an
      * upload. A publication that is running holds the gate's mutating side, so the unit of a pass meets a
      * `publishing` mark only of a publication that is not running.
      *
      * The grants' sweep reads the clock once a pass, in its first unit, as it always did. Where the store removes
      * in parts, the later parts keep that cutoff: a pass ends with the grants that were due when it began, and those
      * that become due meanwhile are the next pass's. */
    def sweep(): F[ArtifactFailure,Int] =
      val metadata = this.metadata.background
      def batch(after: Option[String],removed: Int): F[ArtifactFailure,Int] = metadata.read(_.due(after,limits.sweepBatch,clock.now)).flatMap { ids =>
        F.traverse(ids) { id => mutating {
          // Asked again while the store answers that more is left, each time on the artifact as it is then.
          def unit: F[ArtifactFailure,Option[Artifact]] = metadata.transaction { tx =>
            tx.artifact(id).filter { current =>
              current.expired(clock.now) || current.state == UploadState.Uploading && clock.now-current.lastActivityAt > limits.incompleteSessionTtl
            }.map { current => (current,tx.delete(current.id)) }
          }.flatMap {
            case Some((_,true)) => unit
            case other => F.pure(other.map(_._1))
          }
          unit.flatMap {
            case Some(current) => blocking(payloads.cleanup(current)).as(1)
            case None => F.pure(0)
          }
        }}.flatMap { counts =>
          val total = removed+counts.sum
          if ids.size == limits.sweepBatch then batch(Some(ids.last),total) else F.pure(total)
        }
      }
      def grants(cutoff: Option[Double]): F[ArtifactFailure,Unit] = metadata.transaction { tx =>
        val at = cutoff.getOrElse(clock.now)
        (at,tx.sweepGrants(at))
      }.flatMap((at,more) => if more then grants(Some(at)) else F.unit)
      batch(None,0).tap(_ => grants(None) *> cleanupOrphans(metadata))
    private def issue(tx: MetadataTxn,a: Artifact,identity: Option[Identity],passwordHash: Option[String]): (String,Double) =
      val value = auth.token()
      val expiry = math.min(clock.now+limits.grantTtl,a.expiresAtSeconds.getOrElse(Double.PositiveInfinity))
      tx.putContent(ContentGrant(SecretCodec.sha256(value),a.id,expiry,clock.now,identity.map(_.userId),identity.map(_.tokenId),identity.map(_.tokenDigest),passwordHash))
      tx.trimContent(a.id,limits.maxGrantsPerArtifact,SecretCodec.sha256(value)); (value,expiry)
    def createGrant(identity: Identity,id: String): F[ArtifactFailure,String] = mutating {
      metadata.transaction { tx =>
        Require(auth.live(tx,identity), "unauthorized")
        val a = live(tx,id)
        Require(a.state == UploadState.Ready, "state-conflict")
        Require(a.visibility == Visibility.Internal, "invalid-visibility")
        val value = auth.token()
        tx.putOneTime(OneTimeGrant(SecretCodec.sha256(value),id,identity.userId,clock.now+limits.oneTimeGrantTtl,false,
          Some(identity.userId),Some(identity.tokenId),Some(identity.tokenDigest))); value
      }
    }
    def redeem(id: String,value: String): F[ArtifactFailure,(String,Double)] = mutating {
      metadata.transaction { tx =>
        val a = live(tx,id)
        Require(a.state == UploadState.Ready && a.visibility == Visibility.Internal, "invalid-visibility")
        Require(SecretCodec.canonical(value), "grant-invalid")
        val g = tx.oneTime(SecretCodec.sha256(value)).getOrElse(throw DomainError("grant-invalid"))
        Require(g.artifactId == id && !g.used, "grant-invalid")
        Require(clock.now < g.expiresAt, "grant-expired")
        val user = g.userId.getOrElse(""); val token = g.tokenId.getOrElse(""); val digest = g.tokenDigest.getOrElse("")
        Require(auth.credentialLive(tx.accounts,user,token,digest), "grant-invalid")
        tx.putOneTime(g.copy(used=true)); issue(tx,a,Some(Identity(user,"",token,digest)),None)
      }
    }
    def unlock(id: String,password: String): F[ArtifactFailure,(String,Double)] = mutating {
      metadata.transaction { tx =>
        val a = get(tx,id)
        Require(a.state == UploadState.Ready && a.visibility == Visibility.External && !a.expired(clock.now) &&
          password.nonEmpty && a.externalPasswordHash.exists(SecretCodec.verify(password,_)), "password-invalid")
        issue(tx,a,None,a.externalPasswordHash)
      }
    }
    /** A bearer token's own logout ends no credential: it removes the grants the token made, part by part where the
      * store removes them so, and answers when none is left. After a failure in between the rest is as it was, and the
      * logout is made again. */
    def logout(identity: Identity): F[ArtifactFailure,Unit] = mutating {
      def unit: F[ArtifactFailure,Unit] = metadata.transaction(_.revokeCredential(identity.userId,identity.tokenId)).flatMap(more => if more then unit else F.unit)
      unit
    }
    def logoutContent(value: String): F[ArtifactFailure,Unit] = mutating(metadata.transaction(_.deleteContent(SecretCodec.sha256(value))))
    private def authorized(tx: MetadataReads,id: String,grant: Option[String],password: Option[String],identity: Option[Identity]): Artifact =
      val a = get(tx,id)
      // External callers cannot distinguish absent/expired/incomplete private IDs.
      Require(a.state == UploadState.Ready && !a.expired(clock.now), "not-found")
      val bound = grant.filter(SecretCodec.canonical).flatMap(v => tx.content(SecretCodec.sha256(v))).exists { g =>
        g.artifactId == id && clock.now < g.expiresAt && (
          (a.visibility == Visibility.Internal && g.userId.exists(u => auth.credentialLive(tx.accounts,u,g.tokenId.getOrElse(""),g.tokenDigest.getOrElse("")))) ||
          (a.visibility == Visibility.External && g.passwordHash.nonEmpty && g.passwordHash == a.externalPasswordHash))
      }
      val management = identity.exists(auth.live(tx,_))
      val allowed = a.visibility match
        case Visibility.Public => true
        case Visibility.Internal => management || bound
        case Visibility.External => management || bound || password.exists(p => a.externalPasswordHash.exists(SecretCodec.verify(p,_)))
      Require(allowed, if a.visibility == Visibility.External then "password-required" else "grant-required")
      a
    def externalInfo(id: String): F[ArtifactFailure,Artifact] = reading(read { tx =>
      val a = get(tx,id)
      Require(a.state == UploadState.Ready && a.visibility == Visibility.External && !a.expired(clock.now), "not-found")
      a
    })
    def contentInfo(id: String,grant: Option[String],password: Option[String],identity: Option[Identity]): F[ArtifactFailure,Artifact] =
      reading(read(tx => authorized(tx,id,grant,password,identity)))
    def openContent(id: String,path: String,grant: Option[String],password: Option[String],identity: Option[Identity])
      (own: OpenedPayload => Unit): F[ArtifactFailure,(Artifact,OpenedPayload)] = reading {
      read { tx =>
        val a = authorized(tx,id,grant,password,identity)
        val file = payloads.open(a,path)
        own(file)
        (a,file)
      }
    }
    /** The values of the artifact with what the store keeps beside them; an artifact that was never opened for editing
      * is closed, at revision 0, without values. */
    private def valuesOf(tx: MetadataReads,a: Artifact): ArtifactValues =
      val head = tx.editing(a.id).getOrElse(Editing.none(a.id))
      ArtifactValues(a.id,head.editable,head.revision,head.updatedAt,tx.values(a.id))
    /** A manager reads the values of any stored, unexpired artifact. */
    def values(identity: Identity,id: String): F[ArtifactFailure,ArtifactValues] = reading {
      read { tx =>
        Require(auth.live(tx,identity), "unauthorized")
        valuesOf(tx,live(tx,id))
      }
    }
    /** A reader of the content reads the values with what the request presents for the content: whoever may read the
      * artifact's files may read its values, whether or not it is open for editing. */
    def contentValues(id: String,grant: Option[String],password: Option[String]): F[ArtifactFailure,ArtifactValues] =
      reading(read(tx => valuesOf(tx,authorized(tx,id,grant,password,None))))
    /** Opens an artifact for editing, or closes it: any manager for a ready artifact, its owner alone while it is an
      * upload, as for a patch. An upload that was opened is editable from the moment it is ready; nothing reads or
      * writes its values before. Closing keeps the values and the edits; while it is closed every write is refused,
      * a manager's too. */
    def setEditable(identity: Identity,id: String,editable: Boolean): F[ArtifactFailure,ArtifactValues] = mutating {
      metadata.transaction { tx =>
        Require(auth.live(tx,identity), "unauthorized")
        val a = live(tx,id)
        a.requireOwner(identity.userId)
        val head = tx.editing(id).getOrElse(Editing.none(id))
        if head.editable != editable then tx.putEditing(head.copy(editable=editable))
        ArtifactValues(id,editable,head.revision,head.updatedAt,tx.values(id))
      }
    }
    /** One edit of an artifact the caller has authorised, in the caller's unit of work: the keys it sets and removes
      * change together, under the next revision, and the edit is kept. There is no condition on the revision the writer
      * saw: of two edits of one key the later one holds. An edit that leaves every value as it is, is not recorded and
      * answers the values as they are, so a repeated request adds nothing. `not-editable` while the artifact is closed;
      * `too-large` when the values would exceed their limits; `quota-exceeded` when the history is full, which no
      * edit is dropped to relieve.
      */
    private def edit(tx: MetadataTxn,a: Artifact,author: Option[String],change: ValueChange): ArtifactValues =
      val head = tx.editing(a.id).getOrElse(Editing.none(a.id))
      Require(head.editable, "not-editable")
      val current = tx.values(a.id)
      val next = EditRules.applied(current,change,limits)
      if next == current then ArtifactValues(a.id,true,head.revision,head.updatedAt,current)
      else
        val stored = Exact.utf8(EditRules.encode(change)).length.toLong
        Require(head.revision < limits.maxEdits && stored <= limits.maxEditHistoryBytes - head.historyBytes, "quota-exceeded")
        val now = clock.now
        val revision = head.revision + 1
        tx.putEdit(Edit(a.id,revision,now,author,change))
        tx.putEditing(head.copy(revision=revision,updatedAt=Some(now),historyBytes=head.historyBytes + stored))
        ArtifactValues(a.id,true,revision,Some(now),next)
    /** A manager's edit of a ready artifact; its author is the manager. */
    def putValues(identity: Identity,id: String,change: ValueChange): F[ArtifactFailure,ArtifactValues] = mutating {
      preflight(EditRules.validate(change,limits)) *> metadata.transaction { tx =>
        Require(auth.live(tx,identity), "unauthorized")
        val a = live(tx,id)
        Require(a.state == UploadState.Ready, "state-conflict")
        edit(tx,a,Some(identity.userId),change)
      }
    }
    /** An edit by a reader of the content, authorised as a read of the content is. Its author is the signed-in user
      * whose grant reads an internal artifact; an edit through a public or an external artifact has none. */
    def putContentValues(id: String,grant: Option[String],password: Option[String],change: ValueChange): F[ArtifactFailure,ArtifactValues] = mutating {
      preflight(EditRules.validate(change,limits)) *> metadata.transaction { tx =>
        val a = authorized(tx,id,grant,password,None)
        val author = if a.visibility != Visibility.Internal then None
          else grant.filter(SecretCodec.canonical).flatMap(value => tx.content(SecretCodec.sha256(value))).flatMap(_.userId)
        edit(tx,a,author,change)
      }
    }
    /** A page of the artifact's edits for a manager, the newest first: those whose revision is below `before` (none for
      * a `before` that no revision is below), and the revision below which the next page continues when older edits are
      * left. A page holds at most `limit` edits and ends where [[EditRules.page]] ends it, so it may hold fewer than
      * `limit` while older edits are left. */
    def edits(identity: Identity,id: String,before: Option[Long],limit: Int): F[ArtifactFailure,(Vector[Edit],Option[Long])] = reading {
      read { tx =>
        Require(auth.live(tx,identity), "unauthorized")
        Require(limit > 0 && limit <= limits.maxListLimit, "bad-envelope")
        val found = tx.edits(live(tx,id).id,before,limit)
        val page = EditRules.page(found)
        // Revisions are 1, 2, …: older edits are left exactly while the last one of the page is not the first.
        (page,page.lastOption.map(_.revision).filter(last => last > 1 && (page.size < found.size || found.size == limit)))
      }
    }

  val RestartUploadRequired = "restart-upload-required"
  /** The refusals of a store's admission, by their codes (`ponygirls.runtime.RuntimeFailure`): the queue of its
    * units was full, a unit waited for its turn too long, or the store is closing. The unit did not begin, and
    * nothing of it exists. PostgreSQL's pool raises them, and so do the writers' queue and the readers' admission
    * of the ClickHouse engine. No wiring calls them a failure of its store. */
  private[manure] val AdmissionRefusals: Set[String] = Set("admission-full","admission-timeout","runtime-closed")

package chronicle

import cats.effect.IO
import izumi.functional.bio.{Error2,F}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.retrieval.*
import scala.util.control.NonFatal

private[chronicle] object HeldSearchVerify {
  enum Step { case SourceSeek, Header, ManifestSeek, Intervals, Ranges, Content, Attributes }
  enum Address {
    case Sources(after: Option[UUID])
    case Manifest(after: Option[String])
    case Inventories(sourceHeads: Long,installedHeads: Long)
    case Publication(id: String,slot: Option[Int],count: Option[Int])
  }
  enum Failure {
    case Port(code: String,reason: Option[UnavailableReason])
    case Store(kind: StorageFailureClass)
    case Domain(code: String)
    case NonAdvancingSeek, Unknown
  }
  /** HeldResolvedPrefix certifies what the port resolves at slots [0,N) and reverse legacy admission.
    * The reverse inventory is the port's head enumeration in stored seek-key order. On PostgreSQL that read refuses a head
    * whose stored seek key disagrees with its id (an Unproved finding at the position, never a skipped head), and the
    * stored ranges of the exact token, of an ordinary installation as of a held one, are enumerated and must partition [0,N)
    * (RangeOverlap, RangeGap, RangeSurplus; a head that shares its seek key with another is refused like a misbound one).
    * In memory the ranges are not enumerated: that store builds them only by dense appends at the frontier
    * (MemoryManifest.scala, the part append), so the partition holds by its construction, not by this verifier. */
  enum Result {
    case OrdinaryInstalled, HeldResolvedPrefix, NoPublication
    case OrdinaryOmission(reason: PiecesPreparationJournal.Reason)
    case HeldOmission(reason: HeldPiecesProof.Reason)
    case Missing, Unexpected, Orphan, StaleInstallation, CheckpointMoved
    case InconsistentReceipt, IndexHeader, IndexAttributes, IndexContent, IndexIncomplete
    case Legacy(reason: HeldPiecesProof.Reason)
    case Moved
    case RangeOverlap, RangeGap, RangeSurplus
    case Unproved(step: Step,failure: Failure)
  }
  final case class Finding(address: Address,result: Result)

  private[chronicle] final class InconsistentJournal extends RuntimeException(null,null,false,false)
  private final class NonAdvancing extends RuntimeException(null,null,false,false)
  type Issue = Failure | HeldPiecesWork.Invalid | InconsistentJournal
  final case class Bounds(rows: Int,deadline: ReadDeadline)
  trait Steps[F[+_,+_]] {
    def read[A](step: Step)(work: Reading => A): F[Issue,A]
    def beforeSecondLook: F[Nothing,Unit]
  }
  trait Walk[F[+_,+_]] {
    def run(report: Finding => F[Nothing,Unit]): F[Nothing,Boolean]
  }

  trait Lane {
    def read[A](step: Step)(work: Reading => A): A
  }
  /** A stored range as the store enumerates it; `seek` is the store's own continuation, handed back unchanged. */
  final case class StoredRange(first: Int,count: Int,seek: AnyRef)
  trait Reading {
    def index: RetrievalReads
    /** One page of the stored ranges of this exact token after `after`, by first slot; None where the store has none
      * to enumerate (the default; only the PostgreSQL lane overrides it). */
    def ranges(token: String,after: Option[StoredRange],limit: Int): Option[Vector[StoredRange]] = None
    def sources(after: Option[UUID]): List[SearchFill.Source]
    def source(id: UUID): Option[SearchFill.Source]
    def publicationOf(row: SearchFill.Source): Option[PiecesFill.Publication]
    def ordinary(key: PiecesPreparationJournal.Key): Vector[PiecesPreparationJournal.Attempt]
    def borrow[A](id: UUID)(use: (HeldPiecesWork.View,HeldRestoreJournal.Reader) => A): A
  }

  private val Rows=128
  private val namespace=SessionProjection.piecesNamespace
  private val descriptionHeader=ManifestDescription(Vector.empty,Set.empty,true,false,None)
  private val pairOrder=ProjectionAttribute.ordering
  private def uuid(raw: String): Option[UUID] = scala.util.Try(UUID.fromString(raw)).toOption.filter(_.toString==raw)
  // Only a failed joined read is audit evidence. A failed pause or report must escape the command.
  def observed[A](action: => A): Either[Issue,A] = try Right(action) catch {
    case e: InconsistentJournal => Left(e)
    case _: NonAdvancing => Left(Failure.NonAdvancingSeek)
    case e: HeldPiecesWork.Invalid => Left(e)
    case r: RetrievalError => Left(Failure.Port(r.code,r.reason))
    case d: DomainError => Left(Failure.Domain(d.code))
    case NonFatal(e) => Left(StorageFailure.classOf(e).fold(Failure.Unknown)(Failure.Store.apply))
  }

  private final case class Point(row: Option[SearchFill.Source],life: Incarnation,head: Option[ManifestHead],
    subject: HeldPiecesWork.Subject,proof: Option[HeldPiecesWork.Row],restore: Option[HeldRestoreJournal.Row],
    anchor: Option[StageToken],ordinary: Option[PiecesPreparationJournal.Attempt],publication: Option[PiecesFill.Publication]) {
    def ready: Option[HeldPiecesWork.Subject.Ready] = subject match {
      case s: HeldPiecesWork.Subject.Ready => Some(s)
      case _ => None
    }
    def count: Option[Int] = ready.map(_.binding.count).orElse(ordinary.map(_.binding.count))
  }
  private final case class Look(point: Point,result: Result)
  private final case class Inverse(record: ManifestRecord,look: Look)
  // Positive point checks alone miss an install that disappears between the two walks. Both seek
  // canonical UUIDs by their byte order. Keep an ordered commitment, not an inventory-sized set.
  private final case class Inventory(count: Long,digest: String) {
    def append(look: Look): Inventory = {
      val p=look.point; val row=p.row.get; val head=p.head.get
      val fields=Vector(digest,look.result.toString,row.id.toString,row.published.get.toString,p.life.epoch.toString,
        head.pin.id,head.pin.version,head.metadataRevision)
      Inventory(Math.incrementExact(count),Wire.hash(Json.arr(fields.map(Json.fromString)*).noSpaces))
    }
  }
  private val EmptyInventory=Inventory(0L,Wire.hash("chronicle-held-verifier-inventory-v1"))
  private final case class Audit(clean: Boolean,wanted: Inventory,checked: Inventory)

  import HeldPiecesWork.{Subject,Invalid}
  import PiecesPreparationJournal.{Attempt,Key,Origin,Receipt as OrdinaryReceipt,State}
  import Result.*

  private def withPoint[A](at: Reading,id: UUID,seen: Option[SearchFill.Source] = None)(work: (Point,Option[HeldPiecesWork.View]) => A): A = {
    val source=id.toString; val row=at.source(id)
    if(seen.exists(s => !row.contains(s))) PublicationPieces.stale()
    val life=at.index.incarnation(source); val head=at.index.manifestHead(source)
    val generation=row.filterNot(_.tombstone).flatMap(_.published)
    generation match {
      case None => work(Point(row,life,head,Subject.Absent,None,None,None,None,None),None)
      case Some(g) => at.borrow(id) { (legacy,journal) =>
        val restore=journal.current
        val anchor=restore.flatMap(_.stage).flatMap(t => journal.anchor(t.stage.incarnation,t.stage.version))
        val ordinary=at.ordinary(Key(id,g)).reverseIterator.find(_.receipt.nonEmpty)
        val proof=legacy.checkpoint()
        work(Point(row,life,head,legacy.subject(),proof,restore,anchor,ordinary,ordinary.flatMap(_ => row.flatMap(at.publicationOf))),Some(legacy))
      }
    }
  }

  private def matchesOrdinary(p: Point,a: Attempt): Boolean = p.publication.exists { now =>
    val b=a.binding
    now.owner==b.owner && now.generation==a.key.candidate && now.revision==b.revision &&
      now.revisionBinding.contains(b.revisionBinding) && now.profile==b.profile && (b.origin match {
        case Origin.PublishedFill => b.pointer.contains(now.generation)
        case Origin.Claimed(_,_,_,_) => true // the claimed pointer names the predecessor, not the new publication
      })
  }

  private def heldMatches(index: RetrievalReads,p: Point,r: HeldRestoreJournal.Row): Boolean = {
    val b=r.seal.binding; val target=r.effective.target; val receipt=r.receipt.get; val token=receipt.token.stage
    val current=p.ready.exists(s => s.binding.copy(fence=b.fence)==b)
    val noOrdinaryConflict=p.ordinary.forall { a =>
      matchesOrdinary(p,a) && a.state==State.Sealed && a.receipt.exists {
        case OrdinaryReceipt.Installed(pin) => a.binding.indexed.exists { old =>
          val life=old.incarnation
          life.live && life.epoch<p.life.epoch && a.version.contains(pin.version) &&
            a.stage.contains(StageToken(namespace,a.key.session.toString,life,pin.version,pin.id))
        }
        case _ => false
      }
    }
    current && noOrdinaryConflict && r.phase==HeldRestoreJournal.Phase.Sealed &&
      r.cursor.session==b.source.session && r.cursor.attempt==r.seal.attempt && r.stage.contains(receipt.token) &&
      receipt==r.installed(p.life,receipt.head) && r.verification.exists(_.sealedVersion) && p.life.live &&
      target.incarnation==p.life && p.head.contains(receipt.head) && p.anchor.contains(token) && r.description.contains(target.description) &&
      token==StageToken(namespace,b.source.session.toString,p.life,target.version,receipt.head.pin.id) &&
      receipt.head.pin.version==target.version && r.appended==StageProgress(b.count,target.contentDigest) &&
      index.stageStatus(token)==StageStatus(r.appended,r.verification,Some(receipt.head.pin))
  }

  private def classify(index: RetrievalReads,p: Point): Result = {
    if(p.row.isEmpty) if(p.head.nonEmpty) Orphan else NoPublication
    else if(p.row.exists(_.tombstone)) if(p.life.live || p.head.nonEmpty) Unexpected else NoPublication
    else if(p.row.forall(_.published.isEmpty)) if(p.head.nonEmpty) Unexpected else NoPublication
    else p.restore.filter(r => r.receipt.nonEmpty && p.row.flatMap(_.published).contains(r.seal.binding.source.generation)) match {
      case Some(r) =>
        if(p.head.isEmpty) Missing
        else if(p.ready.exists(s => s.binding.source!=r.seal.binding.source)) StaleInstallation
        else if(heldMatches(index,p,r)) HeldResolvedPrefix else InconsistentReceipt
      case None => p.ordinary match {
        case Some(a) => a.receipt.get match {
          case OrdinaryReceipt.NotIndexed(_,remaining) =>
            if(!matchesOrdinary(p,a) || a.state!=State.NotIndexable || a.reason.isEmpty) InconsistentReceipt
            else if(p.head.nonEmpty) Unexpected
            else if(p.life!=remaining) StaleInstallation
            else OrdinaryOmission(a.reason.get)
          case OrdinaryReceipt.Installed(pin) =>
            if(p.head.isEmpty) Missing
            else if(!p.head.exists(_.pin==pin)) StaleInstallation
            else if(matchesOrdinary(p,a) && a.state==State.Sealed && a.binding.indexed.exists(_.incarnation==p.life) &&
                a.version.contains(pin.version) && p.count.contains(a.binding.count) && p.life.live && a.stage.exists(t =>
                  t==StageToken(namespace,a.key.session.toString,p.life,pin.version,pin.id) &&
                  index.stageStatus(t)==StageStatus(a.appended,Some(SealProgress(a.checked,true)),Some(pin)))) OrdinaryInstalled
            else InconsistentReceipt
        }
        case None if p.head.nonEmpty =>
          if(p.restore.flatMap(_.receipt).exists(r => p.head.contains(r.head))) StaleInstallation else Unexpected
        case None => p.proof.filter(_.omission.nonEmpty) match {
          case Some(checkpoint) if p.row.exists(row => row.published.contains(checkpoint.generation) && row.id==checkpoint.cursor.session) =>
            val exact=p.subject match {
              case Subject.Bad(_,reason) => checkpoint.omission.contains(reason) && checkpoint.basis==reason.toString
              case Subject.Ready(b,fixed,layout) => checkpoint.basis==HeldPiecesWork.fingerprint(b,fixed)+layout
              case _ => false
            }
            if(exact) HeldOmission(checkpoint.omission.get) else CheckpointMoved
          case Some(_) => CheckpointMoved
          case None => Missing
        }
      }
    }
  }

  private def address(source: String,p: Point,slot: Option[Int] = None): Address = Address.Publication(source,slot,p.count)

  private def header(in: Inverse): Result = {
    val r=in.record; val p=in.look.point
    val digest=if(in.look.result==HeldResolvedPrefix) p.restore.get.appended else p.ordinary.get.appended
    val form=if(in.look.result==HeldResolvedPrefix) p.ready.map(_.binding.form) else p.ordinary.get.binding.indexed.map(_.form)
    val expected=p.ready.map(s => ManifestMode.Vectors(SearchUnits.profile(s.binding.profile),s.binding.form))
    if(!p.head.contains(r.head) || r.incarnation!=p.life || r.owners!=Set(p.row.get.owner) || !r.admissionOwner.contains(p.row.get.owner) ||
        r.chunkCount!=digest.next || p.count.exists(_!=r.chunkCount) || r.digest!=digest.digest || !expected.contains(r.mode) ||
        !p.ready.exists(s => form.contains(s.binding.form))) IndexHeader
    else if(r.description.copy(attributes=Vector.empty)!=descriptionHeader) IndexAttributes
    else in.look.result
  }

  /** A dark maintenance walk. Joined reads never hold a transaction across page boundaries or report payloads. */
  final class Impl[F[+_,+_]: Error2](steps: Steps[F],bounds: Bounds) extends Walk[F] {
    import bounds.{rows,deadline}

    private def read[A](step: Step,address: Address)(work: Reading => A): F[Finding,A] =
      steps.read(step)(work).leftMap { issue =>
        Finding(address,issue match {
          case _: InconsistentJournal => InconsistentReceipt
          case e: Invalid => Legacy(e.reason)
          case Failure.Domain("stale-publication") => Moved
          case Failure.Port(_,Some(UnavailableReason.Incomplete)) if step==Step.Content => IndexIncomplete
          case Failure.Port("stale-claim" | "conflict",_) if step==Step.Content => IndexHeader
          case failure: Failure => Unproved(step,failure)
        })
      }

    private def forward(seen: SearchFill.Source): F[Finding,Look] = read(Step.Header,Address.Publication(seen.id.toString,None,None)) { at =>
      withPoint(at,seen.id,Some(seen))((point,_) => Look(point,classify(at.index,point)))
    }

    private def inverse(after: Option[String]): F[Nothing,(Option[String],Either[Finding,Option[Inverse]])] = F.unit.flatMap { _ =>
      // A failure after the seek still belongs to that record, and the walk can advance past it.
      var known=Option.empty[String]
      read(Step.ManifestSeek,Address.Manifest(after)) { at =>
        at.index.manifestRecords(after,1).headOption.map { record =>
          if(after.exists(k => java.util.Arrays.compareUnsigned(k.getBytes(UTF_8),record.source.getBytes(UTF_8))>=0))
            throw new NonAdvancing
          known=Some(record.source)
          val look=uuid(record.source).fold(Look(Point(None,record.incarnation,Some(record.head),Subject.Absent,None,None,None,None,None),Orphan)) { id =>
            withPoint(at,id)((point,_) => Look(point,classify(at.index,point)))
          }
          Inverse(record,look)
        }
      }.attempt.map(answer => (known,answer.left.map(f => known.fold(f)(k => f.copy(address=Address.Publication(k,None,None))))))
    }

    /** A re-opened unit must still name both lifetimes and the whole checkpoint, not just the generation. */
    private def page[A](step: Step,in: Inverse,slot: Option[Int])(work: (RetrievalReads,HeldPiecesWork.View,HeldPiecesWork.Subject.Ready) => A): F[Finding,A] =
      pageAt(step,in,slot)((_,index,legacy,ready) => work(index,legacy,ready))
    private def pageAt[A](step: Step,in: Inverse,slot: Option[Int])(work: (Reading,RetrievalReads,HeldPiecesWork.View,HeldPiecesWork.Subject.Ready) => A): F[Finding,A] = {
      val source=in.record.source; val expected=in.look.point
      read(step,address(source,expected,slot)) { at =>
        withPoint(at,UUID.fromString(source)) { (live,legacy) =>
          if(live!=expected) PublicationPieces.stale()
          work(at,at.index,legacy.get,live.ready.get)
        }
      }
    }

    /** The stored ranges of the exact token, a bounded page a read to an empty page, must start at slot 0, each where the
      * previous ended, and the last must end at N. Every reopened read rebinds the head and token through pageAt. */
    private def partition(in: Inverse): F[Finding,Unit] = {
      val n=in.look.point.ready.get.binding.count.toLong; val token=in.record.head.pin.id
      def fault(result: Result): F[Finding,Unit] = F.fail(Finding(address(in.record.source,in.look.point),result))
      def walk(after: Option[StoredRange],end: Long): F[Finding,Unit] =
        pageAt(Step.Ranges,in,None)((at,_,_,_) => at.ranges(token,after,rows)).flatMap {
          case None => F.unit
          case Some(found) if found.isEmpty => if(end==n) F.unit else fault(RangeGap)
          case Some(found) =>
            val (next,bad)=found.foldLeft((end,Option.empty[Result])) { case ((at,seen),r) =>
              val bound=if(r.first<0) Some(RangeSurplus) else if(r.first<at) Some(RangeOverlap) else if(at>=n) Some(RangeSurplus) else if(r.first>at) Some(RangeGap)
                else if(r.first.toLong+r.count>n) Some(RangeSurplus) else None
              (r.first.toLong+r.count,seen.orElse(bound))
            }
            bad.fold(walk(found.lastOption,next))(fault)
        }
      walk(None,0L)
    }

    private def verifyHeld(in: Inverse): F[Finding,Unit] = {
      val r=in.record; val p=in.look.point; val restore=p.restore.get; val b=p.ready.get.binding
      def finding(result: Result,slot: Option[Int] = None): F[Finding,Unit] = F.fail(Finding(address(r.source,p,slot),result))
      def intervals(after: Long): F[Finding,Unit] = page(Step.Intervals,in,None)((_,legacy,s) => legacy.intervals(s.binding,after,rows)).flatMap {
        case Some(next) if next==after => finding(Legacy(HeldPiecesProof.Reason.Coverage))
        case Some(next) => intervals(next)
        case None => partition(in) *> content(StageProgress.Empty,StageProgress.Empty)
      }
      def content(wanted: StageProgress,actual: StageProgress): F[Finding,Unit] = {
        val first=wanted.next
        page(Step.Content,in,Some(first)) { (index,legacy,s) =>
          val pieces=legacy.pieces(s.binding,first,rows)
          if(pieces.size>rows || pieces.size>b.count-first || pieces.isEmpty && first!=b.count) throw new Invalid(HeldPiecesProof.Reason.Coverage)
          // This is an export proof, not the import borrow. Attribution, original form, rule and count come
          // from the live publication above, joined to the exact already-installed life, head and attempt.
          val held=HeldPublication(namespace,r.source,p.life,r.head.pin,Set(s.binding.source.owner),Some(s.binding.source.owner),
            s.binding.rule,ManifestMode.Vectors(SearchUnits.profile(s.binding.profile),s.binding.form),s.binding.count,r.digest)
          val v=index.publishedVectors(r.source,r.head.pin,first,pieces.size,deadline)(new HeldProof {
            def verify(access: HeldAccess): Boolean = access==HeldAccess.Export(held)
          })
          if(v.held!=held) Left((IndexHeader,first))
          else {
            val returned=if(pieces.isEmpty) Vector.empty else index.manifestPieces(r.source,r.head.pin,first,pieces.size)
            if(v.pieces.size!=pieces.size || returned.size!=pieces.size) Left((IndexContent,first))
            else {
              val bad=pieces.indices.find { i =>
                val w=pieces(i); val x=v.pieces(i); val m=returned(i); val slot=first+i
                x.slot!=slot || m.ordinal!=slot || x.chunkId!=w.chunk.id || m.chunkId!=w.chunk.id || !m.hasVector ||
                  x.ordinal!=w.ordinal || !w.components.exists(c => c.iterator.map(java.lang.Double.doubleToRawLongBits)
                    .sameElements(x.components.iterator.map(java.lang.Double.doubleToRawLongBits))) ||
                  StageProgress.combine(StageProgress.Empty,m.digest)!=HeldProgress.append(StageProgress.Empty,w)
              }
              bad.map(i => (IndexContent,first+i)).toLeft((pieces.foldLeft(wanted)(HeldProgress.append),
                returned.foldLeft(actual)((digest,piece) => StageProgress.combine(digest,piece.digest))))
            }
          }
        }.flatMap {
          case Left((result,slot)) => finding(result,Some(slot))
          case Right((w,a)) if w.next<b.count => content(w,a)
          case Right((w,a)) if w!=a || w!=restore.appended => finding(IndexContent)
          case Right((w,_)) => attributes(in,None,0,HeldPiecesWork.EmptyPairs).flatMap { pairs =>
            val seal=restore.seal
            // Recover the mapping from live immutable identity and freshly folded content, substituting
            // only the historical pre-install policy/head fence. Current policy does not certify bytes.
            val original=b.copy(fence=seal.binding.fence)
            val evidence=HeldPiecesWork.Row(HeldPiecesJournal.Cursor(b.source.session,restore.cursor.attempt,0,HeldPiecesJournal.Phase.Seal),
              b.source.generation,"",0L,w,pairs,"",0,true,None)
            val independentlySealed=HeldPiecesWork.seal(original,evidence)
            if(pairs!=restore.pairs || seal.pairs!=pairs) finding(IndexAttributes)
            else if(independentlySealed!=seal || restore.effective!=seal.request.copy(target=seal.request.target.copy(replaces=restore.effective.target.replaces)))
              finding(InconsistentReceipt)
            else F.unit
          }
        }
      }
      intervals(0L)
    }

    /** The installed side is one head's whole description (the existing maintenance API); the source
      * side seeks bounded tag pages. Compare actual pairs in order, not a stored description digest. */
    private def attributes(in: Inverse,after: Option[ProjectionAttribute],offset: Int,fold: HeldPiecesProof.Pairs): F[Finding,HeldPiecesProof.Pairs] = {
      val tagKey=SessionProjection.Keys.publishedTag.key
      page(Step.Attributes,in,None) { (_,legacy,s) =>
        val tags=after match {
          case Some(p) if p.key.value>tagKey.value => Vector.empty
          case _ => legacy.afterTag(s.binding,after.filter(_.key==tagKey).map(_.value.value),rows)
        }
        (s.fixed.filter(p => after.forall(pairOrder.lt(_,p)))++tags).distinct.sorted(using pairOrder).take(rows)
      }.flatMap { pairs =>
        val attrs=in.record.description.attributes; val end=offset+pairs.size
        if(attrs.slice(offset,end)!=pairs || pairs.isEmpty && offset!=attrs.size)
          F.fail(Finding(address(in.record.source,in.look.point),IndexAttributes))
        else if(pairs.isEmpty) F.pure(fold)
        else attributes(in,pairs.lastOption,end,pairs.foldLeft(fold)(HeldPiecesWork.pairFold))
      }
    }

    private def scan(in: Inverse): F[Finding,Unit] = {
      val where=address(in.record.source,in.look.point)
      in.look.result match {
        case HeldResolvedPrefix | OrdinaryInstalled => header(in) match {
          case HeldResolvedPrefix => verifyHeld(in)
          case OrdinaryInstalled => partition(in) *> attributes(in,None,0,HeldPiecesWork.EmptyPairs).void
          case bad => F.fail(Finding(where,bad))
        }
        case NoPublication => F.fail(Finding(where,Unexpected))
        case bad => F.fail(Finding(where,bad))
      }
    }

    def run(report: Finding => F[Nothing,Unit]): F[Nothing,Boolean] = {
      def emit(audit: Audit,finding: Finding): F[Nothing,Audit] = report(finding).as(finding.result match {
        case HeldResolvedPrefix | OrdinaryInstalled | NoPublication => audit
        case _ => audit.copy(clean=false)
      })
      def source(audit: Audit,seen: SearchFill.Source): F[Nothing,Audit] = forward(seen).attempt.flatMap {
        case Left(finding) => emit(audit,finding)
        case Right(look) => look.result match {
          // The inverse walk reports success only after testing the actual installed record.
          case HeldResolvedPrefix | OrdinaryInstalled => F.pure(audit.copy(wanted=audit.wanted.append(look)))
          case NoPublication => F.pure(audit)
          case _ => steps.beforeSecondLook *> forward(seen).attempt.flatMap {
            case Left(problem) => emit(audit,problem)
            case Right(second) => emit(audit,Finding(address(seen.id.toString,look.point),if(second==look) look.result else Moved))
          }
        }
      }
      def sources(after: Option[UUID],audit: Audit): F[Nothing,Audit] = read(Step.SourceSeek,Address.Sources(after))(_.sources(after)).attempt.flatMap {
        case Left(problem) => emit(audit,problem)
        case Right(page) => F.foldLeft(page)(audit)(source).flatMap(next => page.lastOption.fold(F.pure(next))(row => sources(Some(row.id),next)))
      }
      def records(after: Option[String],audit: Audit): F[Nothing,Audit] = inverse(after).flatMap {
        case (key,Left(problem)) => emit(audit,problem).flatMap(next => key.fold(F.pure(next))(k => records(Some(k),next)))
        case (_,Right(None)) => F.pure(audit)
        case (_,Right(Some(in))) =>
          val where=address(in.record.source,in.look.point)
          val check=scan(in).attempt.flatMap {
            case Left(problem @ Finding(_,Unproved(_,_))) => emit(audit,problem).map(_ -> true)
            case Left(problem @ Finding(_,Moved)) => emit(audit,problem).map(_ -> true)
            case first => steps.beforeSecondLook *> inverse(after).flatMap {
              case (key,Left(problem)) => emit(audit,problem).map(_ -> key.nonEmpty)
              case (_,Right(Some(next))) if in==next => scan(next).attempt.flatMap {
                case Right(_) if first.isRight => emit(audit.copy(checked=audit.checked.append(next.look)),Finding(where,in.look.result))
                case Left(problem @ Finding(_,Unproved(_,_))) => emit(audit,problem)
                case Left(stable) if first.left.toOption.contains(stable) => emit(audit,stable)
                case other => emit(audit,Finding(other.fold(_.address,_ => where),Moved))
              }.map(_ -> true)
              case (_,Right(_)) => emit(audit,Finding(where,Moved)).map(_ -> true)
            }
          }
          check.flatMap((next,advance) => if(advance) records(Some(in.record.source),next) else F.pure(next))
      }
      sources(None,Audit(true,EmptyInventory,EmptyInventory)).flatMap(records(None,_)).flatMap { audit =>
        if(audit.clean && audit.wanted!=audit.checked)
          emit(audit,Finding(Address.Inventories(audit.wanted.count,audit.checked.count),Moved)).map(_.clean)
        else F.pure(audit.clean)
      }
    }
  }
}

private[chronicle] final class HeldSearchVerify(lane: HeldSearchVerify.Lane,beforeSecondLook: IO[Unit],rows: Int = 128,
    deadline: ReadDeadline = ReadDeadline.StoreDefault) {
  import HeldSearchVerify.*
  require(rows>0 && rows<=Rows)
  def run(report: Finding => Unit): IO[Boolean] =
    SearchWalkModule.heldVerify(lane,beforeSecondLook,Bounds(rows,deadline),report)
}

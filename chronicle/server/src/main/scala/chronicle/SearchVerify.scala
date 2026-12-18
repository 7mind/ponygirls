package chronicle

import cats.effect.IO
import izumi.functional.bio.{Error2,F}
import java.util.UUID
import ponygirls.retrieval.*
import scala.concurrent.duration.*

/** Each callback holds one joined reading unit. Only bounded pages, pins, and tallies escape it. */
private[chronicle] final class SearchVerify(lane: SearchVerify.Lane,beforeSecondLook: IO[Unit]) {
  def run(pieces: Boolean,report: SearchVerify.Reporting): IO[Boolean] =
    SearchWalkModule.verify(lane,beforeSecondLook,pieces,report)
}

private[chronicle] object SearchVerify {
  import Kind.*
  import PiecesFill.Expected

  type Failure = WalkFailure | PublicationPieces.NotDense
  trait Steps[F[+_,+_]] {
    def preflight: F[WalkFailure,Unit]
    def read[A](work: Reading => A): F[Failure,A]
    def accountOrder: Ordering[String]
    def edgeOrder: Ordering[AdmissionEdge]
    def beforeSecondLook: F[Nothing,Unit]
    def report[A](record: Reporting => A): F[Nothing,A]
  }
  trait Walk[F[+_,+_]] {
    def run(pieces: Boolean): F[Failure,Boolean]
  }
  final class Impl[F[+_,+_]: Error2](steps: Steps[F]) extends Walk[F] {
    import steps.{beforeSecondLook,read,report}

    def run(pieces: Boolean): F[Failure,Boolean] = {
      def sources(after: Option[UUID]): F[Failure,Unit] = read { at =>
        at.sources(after).map(row => row.id -> inspect(at,row))
      }.flatMap { rows =>
        val unsettled=rows.collect { case (id,seen) if seen.findings.nonEmpty => id }
        val again=if(unsettled.isEmpty) F.pure(Map.empty[UUID,List[Finding]]) else beforeSecondLook *> read { at =>
          unsettled.iterator.map(id => id -> at.source(id).toList.flatMap(inspect(at,_).findings)).toMap
        }
        again.flatMap(second => report { out =>
          rows.foreach { (id,first) =>
            out.summary(first.summary)
            out.confirm(first.findings,second.getOrElse(id,Nil))
            out.examined()
          }
        }) *> rows.lastOption.fold(F.unit)(row => sources(Some(row._1)))
      }

      def records(namespace: Namespace,after: Option[String]): F[Failure,Unit] = read { at =>
        at.index(namespace).manifestRecords(after,RecordPage).map(record => inspectRecord(at,namespace,record,pieces))
      }.flatMap { rows =>
        val suspects=rows.flatMap(row => row.finding.map(row.source -> _))
        reconfirm(after,suspects,TextOrder.codePoints) { (at,seek,keys) =>
          val page=at.index(namespace).manifestRecords(seek,RecordPage)
          val next=Option.when(page.size==RecordPage)(page.last.source)
          val findings=page.iterator.filter(r => keys(r.source)).flatMap(r => inspectRecord(at,namespace,r,false).finding.map(r.source -> _)).toMap
          (next,findings)
        } *> F.traverse_(rows)(row => row.content.fold(F.unit)(verifyContent)) *>
          rows.lastOption.fold(F.unit)(row => records(namespace,Some(row.source)))
      }

      def facts[A](namespace: Namespace,after: Option[A],authority: (Reading,Option[A]) => Vector[A],
        held: (RetrievalReads,Option[A],Int) => AdmissionPage[A],order: Ordering[A],identity: A => (String,String)): F[Failure,Unit] = {
        def page(at: Reading,seek: Option[A]): (Option[A],List[(A,Finding)]) = {
          val wanted=authority(at,seek)
          val stored=held(at.index(namespace),seek,AdmissionRows)
          // Merge only the common covered interval. The index may cut its page short on its byte bound.
          val boundary=List(Option.when(wanted.size==AdmissionRows)(wanted.last),stored.next).flatten.minOption(using order)
          def covered(a: A): Boolean = boundary.forall(order.lteq(a,_))
          val diff=AccountAdmission.difference(wanted.iterator.filter(covered).toSet,stored.rows.iterator.filter(covered).toSet)
          def findings(kind: Kind,values: Set[A]): List[(A,Finding)] = values.toList.sorted(using order).map { fact =>
            val (account,field)=identity(fact)
            fact -> Finding(kind,s"namespace=${namespace.label} account=${quoted(account)} $field")
          }
          (boundary,findings(AdmissionMissing,diff.missing)++findings(AdmissionExtra,diff.extra))
        }
        read(page(_,after)).flatMap { (next,first) =>
          reconfirm(after,first,order) { (at,seek,keys) =>
            val (boundary,findings)=page(at,seek)
            (boundary,findings.iterator.filter((key,_) => keys(key)).toMap)
          } *> next.fold(F.unit)(seek => facts(namespace,Some(seek),authority,held,order,identity))
        }
      }

      steps.preflight *> sources(None) *> F.traverse_(Namespace.values.toList) { ns =>
        records(ns,None) *>
          facts[String](ns,None,_.enabled(_,AdmissionRows),_.admissionAccounts(_,_),steps.accountOrder,a => (a,"fact=enabled")) *>
          facts[AdmissionEdge](ns,None,_.memberships(_,AdmissionRows),_.admissionMemberships(_,_),steps.edgeOrder,
            edge => (edge.account,s"fact=membership group=${quoted(edge.group)}"))
      } *> report(_.clean)
    }

    /** A key beyond the fresh page's shared boundary has not been checked. Follow the seek until every
      * original suspect is covered, without counting new findings or retaining intervening pages. */
    private def reconfirm[K](after: Option[K],suspects: List[(K,Finding)],order: Ordering[K])
      (page: (Reading,Option[K],Set[K]) => (Option[K],Map[K,Finding])): F[Failure,Unit] = {
      def seek(cursor: Option[K],pending: List[(K,Finding)]): F[Failure,Unit] = read { at =>
        page(at,cursor,pending.iterator.map(_._1).toSet)
      }.flatMap { (boundary,found) =>
        val (covered,rest)=pending.partition((key,_) => boundary.forall(order.lteq(key,_)))
        report(out => covered.foreach((key,first) => out.confirm(List(first),found.get(key).toList))) *>
          (if(rest.isEmpty) F.unit else seek(boundary,rest))
      }
      if(suspects.isEmpty) F.unit else beforeSecondLook *> seek(after,suspects)
    }

    private def verifyContent(content: Content): F[Failure,Unit] = {
      import CheckedContent.*
      val source=content.target.session.toString
      def current(index: RetrievalReads): Boolean = index.manifestHead(source).exists(_.pin==content.pin)
      def scanPlan(plan: PublicationPieces.Plan): F[Failure,CheckedContent] = {
        val sharedCount=plan.count.min(content.count)
        def narrow(first: Int,count: Int): F[Failure,CheckedContent] = {
          if(count==1) F.pure(Different(first))
          else {
            val split=count/2
            page(first,split).flatMap {
              case Equal => page(first+split,count-split)
              case failed => F.pure(failed)
            }
          }
        }
        def page(first: Int,count: Int): F[Failure,CheckedContent] = read { at =>
          val index=at.index(Namespace.Pieces)
          if(!current(index)) Moved
          else {
            at.publication.recheck(plan)
            if(count==0) {
              if(plan.count==content.count) Equal else Different(first)
            } else {
              val observed=index.manifestPieces(source,content.pin,first,count)
              val wanted=at.publication.pieces(plan,first,count,PublicationPieces.Selection.Whole)
              val slots=Iterator.range(first,first+count)
              slots.find { slot =>
                val n=slot-first
                !wanted.lift(n).exists { piece =>
                  val vector=Option.unless(piece.vector==PublicationPieces.VectorBits.Absent)(piece.vector.widened.map(_.toDouble).toList)
                  val digest=StageProgress.pieceDigest(SessionProjection.pieceChunk(piece.value.chunk),vector)
                  piece.slot==slot && observed.lift(n).contains(ManifestPiece(slot,piece.id.toString,digest,vector.nonEmpty))
                }
              }.fold[CheckedContent](Equal)(Different(_))
            }
          }
        }.catchAll {
          case e: DomainError if e.code=="stale-publication" => F.pure(Moved)
          // A whole page can be refused without giving the damaged slot (or its byte size).
          case _: PublicationPieces.NotDense if count>0 => narrow(first,count)
          case e: RetrievalError if count>0 && (e.reason.contains(UnavailableReason.Incomplete) ||
              (count>1 && e.reason.contains(UnavailableReason.CapacityExceeded))) => narrow(first,count)
          case e => F.fail(e)
        }
        def pages(first: Int): F[Failure,CheckedContent] = {
          val count=(sharedCount-first).min(PiecePage)
          if(count==0 && first>0 && sharedCount==content.count && sharedCount==plan.count) F.pure(Equal)
          else page(first,count).flatMap {
            case Equal if count>0 => pages(first+count)
            case result => F.pure(result)
          }
        }
        pages(0)
      }
      // A flat archive plan infers its count from the last slot. The pointer and pin can stay the same
      // when a missing slot is restored, so each look must seek that count again.
      def scan: F[Failure,CheckedContent] = read { at =>
        Option.when(current(at.index(Namespace.Pieces)))(at.publication.plan(content.target))
      }.flatMap {
        case Some(plan) => scanPlan(plan)
        case None => F.pure(Moved)
      }.catchAll {
        case e: DomainError if e.code=="stale-publication" => F.pure(Moved)
        case e => F.fail(e)
      }
      scan.flatMap {
        case CheckedContent.Equal => F.unit
        case CheckedContent.Moved => report(_.moved())
        case CheckedContent.Different(_) => beforeSecondLook *> scan.flatMap {
          case CheckedContent.Different(slot) => report(_.add(Finding(PiecesContent,s"session=$source slot=$slot")))
          case _ => report(_.moved())
        }
      }
    }
  }

  private def inspect(at: Reading,row: SearchFill.Source): SessionLook = {
    val source=row.id.toString
    val findings=List.newBuilder[Finding]
    def add(kind: Kind,context: String): Unit = findings+=Finding(kind,s"session=$source $context")
    if(at.headDiffers(row)) {
      if(row.tombstone) {
        val live=Namespace.values.filter(ns => at.index(ns).incarnation(source).live).map(_.label).mkString(",")
        add(TombstoneLive,s"namespaces=$live")
      } else {
        val observed=at.index(Namespace.Heads).manifestHead(source).map(_.pin.version)
        observed match {
          case None => add(HeadMissing,s"revision=${row.revision}")
          case Some(version) => add(HeadOutdated,s"revision=${row.revision} installed=${quoted(version)}")
        }
      }
    }
    val pieces=at.index(Namespace.Pieces)
    val held=pieces.manifestHead(source)
    val summary=if(row.tombstone) {
      held.foreach(h => add(PiecesUnexpected,s"reason=tombstone installed=${quoted(h.pin.version)}"))
      None
    } else {
      val expected=at.expected(row)
      expected.expected match {
        case Expected.Install(plan) =>
          if(held.isEmpty) add(PiecesMissing,s"generation=${plan.publication.generation}")
          else if(!names(held.get.pin,plan.publication.generation))
            add(PiecesOther,s"generation=${plan.publication.generation} installed=${quoted(held.get.pin.version)}")
          None
        case _ if row.published.exists(generation => held.exists(h => names(h.pin,generation))) &&
            expected.alreadyInstalled(held,pieces.incarnation(source)) => Some(RetainedInstallations)
        case Expected.Absent =>
          held.foreach(h => add(PiecesUnexpected,s"reason=unpublished installed=${quoted(h.pin.version)}"))
          None
        case Expected.Held(why) =>
          val reason=heldReason(why)
          held.foreach { h =>
            // A disagreement with an installed receipt for this generation belongs to the receipt check,
            // not to the policy hold. Without that receipt the installation is still unexpected.
            val receiptDiffers=row.published.exists(g => names(h.pin,g) &&
              expected.installed.exists(r => names(r.pin,g) && !r.matches(Some(h),pieces.incarnation(source))))
            if(!receiptDiffers) add(PiecesUnexpected,s"reason=$reason installed=${quoted(h.pin.version)}")
          }
          Some(reason)
        case Expected.NotIndexable(why) =>
          val reason=omittedReason(why)
          held.foreach(h => add(PiecesUnexpected,s"reason=$reason installed=${quoted(h.pin.version)}"))
          Some(reason)
      }
    }
    SessionLook(findings.result(),summary)
  }

  private def inspectRecord(at: Reading,namespace: Namespace,record: ManifestRecord,readback: Boolean): RecordLook = {
    val source=record.source
    val display=canonicalId(source).fold(quoted(source))(_.toString)
    val clear=RecordLook(source,None,None)
    def finding(kind: Kind,context: String): RecordLook = RecordLook(source,Some(Finding(kind,s"session=$display $context")),None)
    canonicalId(source).flatMap(at.source) match {
      case None => finding(Orphan,s"namespace=${namespace.label}")
      case Some(row) if namespace==Namespace.Pieces && !row.tombstone && row.published.exists(names(record.head.pin,_)) =>
        val expected=at.expected(row)
        val actual=record.head.pin
        val generation=row.published.get
        expected.installed match {
          case None if expected.expected.isInstanceOf[Expected.Install] => finding(ReceiptMissing,s"generation=$generation")
          case Some(receipt) =>
            val life=at.index(namespace).incarnation(source)
            val samePinAndCount=receipt.pin==actual && receipt.count==record.chunkCount
            val result=if(samePinAndCount && receipt.incarnation.contains(life)) clear else {
              def incarnation(i: Incarnation): String = s"${i.epoch}:${i.live}"
              finding(ReceiptMismatch,s"generation=$generation installed=${quoted(actual.version)} pin=${quoted(actual.id)} count=${record.chunkCount} " +
                s"incarnation=${incarnation(life)} receipt=${quoted(receipt.pin.version)} receipt-pin=${quoted(receipt.pin.id)} " +
                s"receipt-count=${receipt.count} receipt-incarnation=${receipt.incarnation.fold("missing")(incarnation)}")
            }
            // The head and receipt pin the content independently of an incarnation discrepancy.
            result.copy(content=Option.when(readback && expected.readable && samePinAndCount)(
              Content(PublicationPieces.Target.Verify(row.id,generation),actual,record.chunkCount)))
          case _ => clear
        }
      case _ => clear
    }
  }

  val SecondLookPause=100.millis
  val PrintedPerClass=20
  val PiecePage=256
  val SourcePage=128
  val RecordPage=32
  val AdmissionRows=128
  private val RetainedInstallations="retained-installations"
  private val ProgressEvery=1000

  enum Namespace(val label: String) {
    case Heads extends Namespace(SessionProjection.headsNamespace)
    case Pieces extends Namespace(SessionProjection.piecesNamespace)
  }
  enum Kind(val label: String) {
    case TombstoneLive extends Kind("tombstone-live")
    case HeadMissing extends Kind("head-missing")
    case HeadOutdated extends Kind("head-outdated")
    case PiecesMissing extends Kind("pieces-missing")
    case PiecesOther extends Kind("pieces-other")
    case PiecesUnexpected extends Kind("pieces-unexpected")
    case ReceiptMissing extends Kind("receipt-missing")
    case ReceiptMismatch extends Kind("receipt-mismatch")
    case Orphan extends Kind("orphan")
    case AdmissionMissing extends Kind("admission-missing")
    case AdmissionExtra extends Kind("admission-extra")
    case PiecesContent extends Kind("pieces-content")
  }
  private def heldReason(why: PiecesFill.Hold): String = why match {
    case PiecesFill.Hold.EmbeddingSpace => "held-embedding-space"
    case PiecesFill.Hold.StoredForm => "held-stored-form"
    case PiecesFill.Hold.OwnerDisabled => "held-owner-disabled"
    case PiecesFill.Hold.IndexingDisabled => "held-indexing-disabled"
  }
  private def omittedReason(why: PiecesPreparationJournal.Reason): String = s"not-indexable-${why.toString.toLowerCase(java.util.Locale.ROOT)}"
  private def quoted(raw: String): String = io.circe.Json.fromString(raw).noSpaces
  private def canonicalId(raw: String): Option[UUID] = scala.util.Try(UUID.fromString(raw)).toOption.filter(_.toString==raw)
  private def names(pin: ManifestPin,generation: UUID): Boolean = pin.version.startsWith(s"$generation.")

  trait Lane {
    def preflight(): Unit
    def read[A](work: Reading => A): A
    def accountOrder: Ordering[String]
    def edgeOrder: Ordering[AdmissionEdge] = Ordering.Tuple2(using accountOrder,Ordering.String).on(a => (a.account,a.group))
  }
  trait Reading {
    def sources(after: Option[UUID]): List[SearchFill.Source]
    def source(id: UUID): Option[SearchFill.Source]
    def headDiffers(row: SearchFill.Source): Boolean
    def expected(row: SearchFill.Source): PiecesFill.Expectation
    def index(namespace: Namespace): RetrievalReads
    def publication: PublicationPieces
    def enabled(after: Option[String],limit: Int): Vector[String]
    def memberships(after: Option[AdmissionEdge],limit: Int): Vector[AdmissionEdge]
  }
  final case class Finding(kind: Kind,detail: String)
  private final case class SessionLook(findings: List[Finding],summary: Option[String])
  private final case class Content(target: PublicationPieces.Target.Verify,pin: ManifestPin,count: Int)
  private final case class RecordLook(source: String,finding: Option[Finding],content: Option[Content])
  private enum CheckedContent {
    case Equal,Moved
    case Different(slot: Int)
  }

  def reporting(print: String => Unit)(run: Reporting => IO[Boolean]): IO[Boolean] = IO.defer {
    val report=new Reporting(print)
    IO.defer(run(report)).guaranteeCase(outcome => IO(report.finish(outcome.isSuccess)))
  }
  final class Reporting private[SearchVerify] (print: String => Unit) {
    private var sessions=0L
    private var moving=0L
    private var discrepancies=Map.empty[Kind,Long]
    private var summaries=Map.empty[String,Long]

    def clean: Boolean = discrepancies.isEmpty
    def summary(reason: Option[String]): Unit = reason.foreach(key => summaries=summaries.updated(key,summaries.getOrElse(key,0L)+1))
    def moved(): Unit = moving+=1
    def examined(): Unit = {
      sessions+=1
      if(sessions%ProgressEvery==0) print(s"search-verify progress examined=$sessions")
    }
    def add(finding: Finding): Unit = {
      val count=discrepancies.getOrElse(finding.kind,0L)+1
      discrepancies=discrepancies.updated(finding.kind,count)
      if(count<=PrintedPerClass) print(s"search-verify ${finding.kind.label} ${finding.detail}")
    }
    def confirm(first: List[Finding],second: List[Finding]): Unit = {
      // A newer detail can still be the same class for the original key.
      val stable=first.flatMap(f => second.find(_.kind==f.kind))
      stable.foreach(add)
      if(first.size!=stable.size) moved()
    }
    private[SearchVerify] def finish(completed: Boolean): Unit = {
      val reasons=PiecesFill.Hold.values.map(heldReason)++PiecesPreparationJournal.Reason.values.map(omittedReason)++Array(RetainedInstallations)
      val counts=Kind.values.map(k => s"${k.label}=${discrepancies.getOrElse(k,0L)}") ++ reasons.map(r => s"$r=${summaries.getOrElse(r,0L)}")
      val note=if(moving>0) " rerun=settles-moving" else ""
      print(s"search-verify final completed=$completed examined=$sessions moving=$moving ${counts.mkString(" ")}$note")
    }
  }
}

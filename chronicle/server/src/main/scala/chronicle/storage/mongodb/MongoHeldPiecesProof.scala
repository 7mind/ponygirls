package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import ponygirls.mongodb.{ReadUnit, Stored, WriteUnit}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

/** Dark entry on the joined MongoDB runtime. Every write, even only a proof checkpoint, commits through
  * the same runtime fence as publication, consent, target and incarnation writers. */
private[mongodb] final class MongoHeldPiecesProof(storage: MongoStorage, catalog: IndexProfileCatalog,
    check: MongoStrictCheck) extends HeldPiecesWork.Store {
  def this(storage: MongoStorage, catalog: IndexProfileCatalog, resolution: MongoSearchStartup.Resolved) =
    this(storage, catalog, MongoStrictCheck.direct(storage, catalog, resolution))

  import HeldPiecesProof.*
  import HeldPiecesWork.*
  import MongoHeldPiecesProof.*

  private val deployed = catalog.preferred
  private[mongodb] val search = storage.searchUnits.getOrElse(throw new NotBuilt("held pieces proof", None))
  require(search.publicationProfile == SearchUnits.profile(deployed) && catalog.knownProfiles == storage.knownProfiles)
  def producer: HeldPiecesProof = new HeldPiecesProducer(this)

  def unit[A](id: UUID, writing: Boolean)(work: View => A): A = {
    if (writing) storage.unit(Checkpoint) { unit =>
      search.jointOn(unit, MongoSearchUnits.Switches.Facts) { (scope, pieces, _) =>
        joined(unit, id, pieces, Some(unit), scope)(work)
      }
    } else detached(id)(work)
  }

  private def detached[A](id: UUID)(work: View => A): A = {
    // Use this runtime's writer to settle any lost checkpoint acknowledgement before the
    // first observation. These short units do not write or acquire switch reservations.
    def read[B](observe: View => B): B = storage.writing { unit =>
      search.jointOn(unit, MongoSearchUnits.Switches.Facts) { (scope, pieces, _) => joined(unit, id, pieces, None, scope)(observe) }
    }
    def observation(v: View): (Subject, Option[Row]) = (v.subject(), v.checkpoint())
    var seen = read(observation)
    var first = true
    // A repeatable snapshot spanning the user's callback cannot authenticate a later invocation.
    // Observe the subject and its exact checkpoint together on each probe, and bind each page
    // to the last observed pair inside the page's own snapshot. Joined writer borrows stay joined.
    val view = new View {
      def subject(): Subject = {
        if (!first) seen = read(observation)
        first = false
        seen._1
      }
      def checkpoint(): Option[Row] = seen._2
      def save(row: Row): Unit = throw new IllegalStateException("read-only held proof")
      def erase(): Unit = throw new IllegalStateException("read-only held proof")
      private def page[B](fetch: View => B): B = read { v =>
        if (observation(v) != seen) PublicationPieces.stale()
        fetch(v)
      }
      def intervals(b: Binding, after: Long, limit: Int): Option[Long] = page(_.intervals(b, after, limit))
      // A page's bits must be those the seal committed. An ordinary row's vector has no second copy to compare with.
      def pieces(b: Binding, first: Int, limit: Int): Vector[RestorePiece] = page { v =>
        val all = v.pieces(b, 0, Int.MaxValue)
        seen._2.filter(inSeal).foreach(r => if (!commits(r, all)) PublicationPieces.stale())
        all.slice(first, first + limit)
      }
      def tags(b: Binding, locator: String, limit: Int): Vector[(ProjectionAttribute, String)] = page(_.tags(b, locator, limit))
      def afterTag(b: Binding, after: Option[String], limit: Int): Vector[ProjectionAttribute] = page(_.afterTag(b, after, limit))
    }
    scoped(view, false)(work)
  }

  def withJoinedSeal[A](unit: WriteUnit, index: RetrievalReads, scope: SearchUnitsViews.Scope, expected: Seal)(work: Reading => A): A =
    joined(unit, expected.binding.source.session, index, None, scope)(v => new HeldPiecesProducer(this).borrow(v, expected)(work))

  def joined[A](unit: ReadUnit, id: UUID, index: RetrievalReads, writing: Option[WriteUnit], scope: SearchUnitsViews.Scope)(work: View => A): A = {
    val witness = check(unit)
    val journal = new MongoHeldPiecesJournal.Rows(unit, id)
    scoped(new ReadingUnit(unit, id, index, witness, journal, writing.map(_ -> scope), verifying = false), writing.nonEmpty)(work)
  }

  /** The verifier already confirmed the kept occurrence on this snapshot. No writer reservation or proof producer. */
  def joinedVerifyView[A](unit: ReadUnit, id: UUID, index: RetrievalReads, witness: MongoSearchStartup.Witness)(work: View => A): A =
    scoped(new ReadingUnit(unit, id, index, witness, new MongoHeldPiecesJournal.Rows(unit, id), None, verifying = true), false)(work)

  private final class ReadingUnit(unit: ReadUnit, id: UUID, index: RetrievalReads, deployment: MongoSearchStartup.Witness,
      journal: MongoHeldPiecesJournal.Rows, writer: Option[(WriteUnit, SearchUnitsViews.Scope)], verifying: Boolean) extends View {
    private var before = if (verifying) None else journal.get()
    private var payload = Option.empty[(Binding, String, Vector[RestorePiece])]
    def checkpoint(): Option[Row] = journal.get()
    def erase(): Unit = {
      val (write, scope) = writer.get
      scope.mutate { journal.erase(write, before.get); before = None }
    }
    def save(next: Row): Unit = {
      val (write, scope) = writer.get
      scope.mutate { journal.save(write, before, next); before = Some(next) }
    }

    private def authority(): Either[Subject, Bound] = Sources.get(unit, id).filterNot(_.tombstone).flatMap(s => s.published.map(s -> _)) match {
      case None => Left(Subject.Absent)
      case Some((source, ptr)) =>
        try {
          val g = need(Generations.get(unit, ptr.generation), Reason.Lineage)
          requireFact(g.source == id && g.revision == ptr.revision && g.published, Reason.Lineage)
          // The exact pointed generation retired is an unreadable form, as on PostgreSQL; a different one stays a lineage failure.
          requireFact(g.current && !g.retired, Reason.Form)
          val pin = ptr match {
            case PublishedGeneration.Flat(_, _) => requireFact(g.flat, Reason.Lineage); None
            case PublishedGeneration.Lineage(_, _, line, version) =>
              requireFact(g.lineageId.contains(line) && g.version.contains(version), Reason.Lineage)
              Some(SessionProjection.LineagePin(line, version))
          }
          val registered = need(Registry.get(unit, g.profile), Reason.Profile)
          val space = need(Registry.spaces.in(unit).get(registered.space), Reason.Profile)
          val descriptor = Wire.parse(Stored(Registry.spaces.name, space).text(Registry.Descriptor))
          val original = profile(registered.profile, registered.space, descriptor, registered.policy, registered.descriptor)
          if (!verifying && original.embedding.id == deployed.embedding.id) Left(Subject.SameSpace)
          else {
            val birth = need(MongoPublicationPieces.binding(unit, id, 1), Reason.Revision)
            val revision = need(MongoPublicationPieces.binding(unit, id, ptr.revision), Reason.Revision)
            val description = need(Content.description(unit, id, ptr.revision, None), Reason.Revision)
            val published = need(Published.get(unit, id), Reason.Coverage)
            requireFact(published.source == id && published.owner == source.owner && published.generation == g.id && published.lineage == g.lineage &&
              published.profile == g.profile && published.revision == g.revision && published.version == g.version.getOrElse(0) &&
              published.current && !published.retired, Reason.Identity)
            val metadata = description.request.metadata
            requireFact(Published.tagged(published.generated, metadata.tags) == (published.generated, published.metadata) &&
              published.project == metadata.project && published.branch == metadata.gitBranch &&
              published.start == metadata.startedAt.flatMap(SearchPolicy.microsecond) &&
              published.described == Revisions.described(description.request), Reason.Attributes)
            val m = MongoHeldPiecesInventory.membership(unit, g, published)
            val enabled = need(Users.get(unit, source.owner), Reason.Identity).enabled
            val target = Targets.get(unit, source.owner)
            requireFact((!enabled || target.nonEmpty) && target.forall(t => Registry.get(unit, t.profile).nonEmpty), Reason.Profile)
            val consent = storage.ownerIndexing(unit, source.owner, None)
            val fence = Fence(enabled, target, ChronicleIndexing.Eligibility(consent.allowed, consent.epoch), deployment.profile,
              index.incarnation(id.toString), index.manifestHead(id.toString))
            val origin = Source(id, birth, source.owner, g.id, g.revision, revision, pin)
            val binding = Binding(origin, original, g.pieceForm, LexicalRule.id, g.pieces, fence)
            Right(Bound(binding, fixed(origin, metadata), m, s"/${deployment.ordinal}/${m.stamp}"))
          }
        } catch { case e: Invalid => Left(Subject.Bad(ptr.generation, e.reason)) }
    }
    private def current(b: Binding): Bound = authority() match {
      case Right(found) if found.binding == b => found
      case _ => PublicationPieces.stale()
    }
    private def evidence(at: Bound): Vector[RestorePiece] = payload match {
      case Some((b, stamp, pieces)) if b == at.binding && stamp == at.layout => pieces
      case _ =>
        val read = MongoHeldPiecesInventory.prove(unit, at.binding, at.membership)
        payload = Some((at.binding, at.layout, read))
        read
    }
    def subject(): Subject = authority().fold({
      // A publication beyond the physical evidence budget is unproved, not a bad installed header.
      case Subject.Bad(_, Reason.Count) if verifying && index.manifestHead(id.toString).nonEmpty =>
        throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
      case other => other
    }, at => {
      try {
        if (!verifying) checkpoint().filter(r => r.omission.isEmpty && r.cursor.phase == HeldPiecesJournal.Phase.Seal &&
          r.basis == fingerprint(at.binding, at.fixed) + at.layout).foreach { r =>
          val pieces = evidence(at)
          // On sealing a still-open proof, compare the fold to the same snapshot as the reverse inventory.
          // Once sealed the restore writer compares the independent fold of the actual port appends.
          if (!r.done) requireFact(commits(r, pieces), Reason.Piece)
        }
        Subject.Ready(at.binding, at.fixed, at.layout)
      } catch { case e: Invalid => Subject.Bad(at.binding.source.generation, e.reason) }
    })
    def intervals(b: Binding, after: Long, limit: Int): Option[Long] = { val _ = evidence(current(b)); None }
    def pieces(b: Binding, first: Int, limit: Int): Vector[RestorePiece] = evidence(current(b)).slice(first, first + limit)
    private def generated(b: Binding) = current(b).membership.serving.generated
    def tags(b: Binding, locator: String, limit: Int): Vector[(ProjectionAttribute, String)] = {
      val all = generated(b)
      val from = Option.when(locator.nonEmpty)(all.find(t => Wire.hash(t) == locator).getOrElse(PublicationPieces.stale()))
      tagPage(all, from, limit).map(p => p -> Wire.hash(p.value.value))
    }
    def afterTag(b: Binding, after: Option[String], limit: Int): Vector[ProjectionAttribute] = tagPage(generated(b), after, limit)
  }
}

private[mongodb] object MongoHeldPiecesProof {
  val Checkpoint = "heldPiecesCheckpoint"
  private final case class Bound(binding: HeldPiecesProof.Binding, fixed: Vector[ProjectionAttribute],
    membership: MongoHeldPiecesInventory.Membership, layout: String)
  private def inSeal(r: HeldPiecesWork.Row): Boolean = r.omission.isEmpty && r.cursor.phase == HeldPiecesJournal.Phase.Seal
  private def commits(r: HeldPiecesWork.Row, pieces: Vector[RestorePiece]): Boolean =
    pieces.foldLeft(StageProgress.Empty)(HeldProgress.append) == r.content
  private def need[A](a: Option[A], reason: HeldPiecesProof.Reason): A = a.getOrElse(throw new HeldPiecesWork.Invalid(reason))
  def tagPage(generated: Vector[String], after: Option[String], limit: Int): Vector[ProjectionAttribute] = {
    val pair = SessionProjection.Keys.publishedTag.pair
    generated.map(pair).filter(p => after.forall(a => ProjectionAttribute.ordering.lt(pair(a), p)))
      .sorted(using ProjectionAttribute.ordering).take(limit)
  }
}

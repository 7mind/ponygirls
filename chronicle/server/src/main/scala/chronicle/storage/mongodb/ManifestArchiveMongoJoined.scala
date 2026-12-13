package chronicle.storage.mongodb

import chronicle.*
import java.time.Clock
import java.util.UUID
import ponygirls.auth.IndexingService
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.retrieval.{EpochSeconds, MemberRef, MembersRequest, Ranked, RankRequest, ReadDeadline, RetrievalError, RetrievalLayout, RetrievalProfile, RetrievalReads, RetrievalScope, UnavailableReason, ValueCorpus}
import ponygirls.retrieval.mongodb.{MongoRetrieval, RetrievalLimits}
import scala.concurrent.duration.*
import ManifestArchiveInterfaces.*

private[mongodb] object ManifestArchiveMongoJoined {
  type Rank = (RetrievalReads, RankRequest, Option[QualifyingIds], List[Double]) => Ranked
  trait Observer {
    def retrieval(scope: RetrievalScope, deadline: ReadDeadline, ids: Option[QualifyingIds]): Unit = ()
    def fetched(id: UUID): Unit = ()
    def projected(statements: Int, bytes: Long): Unit = ()
  }
  object Silent extends Observer
  private final case class ReadEpochs(security: Long, indexing: Long)
  private val active = new ThreadLocal[Boolean]
  private val ceiling = ArchiveSearchPolicy.statementDeadlineMillis.millis
}

/** Dark assembly only: the borrower opens no independent index or account snapshot and installs nothing. */
private[mongodb] final class ManifestArchiveMongoJoined(storage: MongoStorage, config: Config, profile: IndexProfile,
    settings: SearchDoor.SharedIndex, clock: Clock, ticker: () => Long = () => System.nanoTime(),
    dispatch: ManifestArchiveMongoJoined.Rank = ManifestArchiveRanks.rank, observer: ManifestArchiveMongoJoined.Observer = ManifestArchiveMongoJoined.Silent)
    extends Joined {
  import ManifestArchiveMongoJoined.*
  import ManifestArchiveMongoStatements.mismatch

  Check(settings.scan == SearchDoor.Scan.Exact && storage.searchUnits.exists(_.publicationProfile == SearchUnits.profile(profile)),
    "config", "the MongoDB Archive needs joined exact Manifest reads for its deployed profile")
  private val preferences = Some(MongoAccounts.preferenceDocuments(IndexingService.Chronicle, config.indexingPolicy))
  private def manifest(namespace: String, retrieval: Option[RetrievalProfile]): MongoRetrieval =
    new MongoRetrieval(namespace, retrieval, SearchPolicy.candidatesPerLeg, preferences, RetrievalLimits.production, RetrievalLayout.Manifest)
  private val pubs = manifest(SessionProjection.piecesNamespace, Some(SearchUnits.profile(profile)))
  private val raw = manifest(SessionProjection.headsNamespace, None)

  protected def read[A](reader: String, page: Page, budget: ReadBudget)(work: ReadUnit => A): A = {
    if (active.get()) throw new IllegalStateException("nested Archive read")
    val deadline = new ManifestArchiveDeadline(settings.within, ticker)
    val cards = page.surface == Surface.Cards
    val charges = List.newBuilder[Long]
    val measured = if (!cards) ReadBudget.unrestricted else ArchiveSearchPolicy.budget(ReadBudget.admitted(new ReadAdmission {
      def consume(bytes: Long): Unit = { charges += bytes; () }
    }))
    def outside(): FiniteDuration = bounded(deadline.leftNanos.nanos.min(ceiling))
    def epochs(unit: ponygirls.mongodb.ReadUnit): ReadEpochs = {
      outside()
      val security = Epochs.security(unit)
      ReadEpochs(security, Epochs.indexing(unit, Some(outside())))
    }
    try {
      active.set(true)
      val (answer, observed) = try storage.reading { unit =>
        val sampledEpochs = epochs(unit)
        val sampled = EpochSeconds.fromInstant(clock.instant())
        val thread = Thread.currentThread()
        var open = true
        var statement = Option.empty[ManifestArchiveDeadline]
        def left(): FiniteDuration = {
          if (Thread.currentThread() != thread || !open) throw new IllegalStateException("Archive read used outside its callback")
          val pageLeft = deadline.leftNanos.nanos
          val available = if (cards) pageLeft.min(ceiling) else pageLeft
          bounded(statement.fold(available)(limit => available.min(limit.leftNanos.nanos)))
        }
        def check(): Unit = { left(); () }
        def operation[B](body: => B): B = {
          check()
          val previous = statement
          if (cards && previous.isEmpty) statement = Some(new ManifestArchiveDeadline(ceiling, ticker))
          try body finally { check(); statement = previous }
        }
        try SearchUnitsViews.scoped { scoped => SearchNative.reading(unit) { native =>
          val pieces = scoped.reads(pubs.reads(unit))
          val heads = scoped.reads(raw.reads(unit))
          val statements = new ManifestArchiveMongoStatements(storage, unit, reader, () => left().min(unit.statementLimit), observer.projected)
          val authority = new ManifestArchiveMongoAuthority(unit, statements, pieces)
          val hydrate = new ManifestArchiveMongoHydration(unit, statements, authority, heads, measured, observer.fetched)
          val fields = new ManifestArchiveMongoFields(statements, reader, page, hydrate, check, measured)
          val fieldOps = new Fields {
            def browse() = operation(fields.browse())
            def qualifyingIds(expression: ArchiveExpression) = operation(fields.qualifyingIds(expression))
            def finishList(facts: Facts) = operation(fields.finishList(facts))
            def finishClauses(facts: Facts) = operation(fields.finishClauses(facts))
          }
          val hydrateOps = new Hydration {
            def bind(address: Address) = operation(hydrate.bind(address))
            def piece(ref: Bound) = operation(hydrate.piece(ref))
          }
          val admitted = statements.owners.nonEmpty // Admission comes before any count, cut or user callback.
          val result = work(new ReadUnit {
            def fields: Fields = { check(); fieldOps }
            def hydration: Hydration = { check(); hydrateOps }
            def now: EpochSeconds = { check(); sampled }
            def remaining: ReadDeadline = ReadDeadline.Within(left())
            def members[B](request: MembersRequest, initial: B)(append: (B, MemberRef) => B): B = operation {
              if (!admitted) initial
              else {
                val bounded = request.copy(deadline = remaining)
                observer.retrieval(request.scope, bounded.deadline, None)
                (if (request.corpus == ValueCorpus.Heads) heads else pieces).members(bounded, initial)(append)
              }
            }
            def rank(request: RankRequest, ids: Option[QualifyingIds], vector: List[Double]): Ranked = operation {
              val bounded = request.copy(deadline = remaining)
              observer.retrieval(request.scope, bounded.deadline, ids)
              dispatch(pieces, bounded, ids, vector)
            }
            def semantic(): (StoredVector, Int) = operation {
              Check(admitted, "unauthorized", "reader disabled")
              if (statements.indexing(reader).allowed) {
                val known = Targets.get(unit, reader, statements.within).flatMap(t => Registry.get(unit, t.profile, statements.within))
                  .exists(registered => IndexPolicy.values.exists(_.toString == registered.policy))
                Check(known, "unavailable", "index profile has no verified descriptor")
              }
              val standing = storage.embeddingStanding.on(native).visible(reader)
              Check(!standing.unknown, "unavailable", "visible publications or owner targets have an unknown or incompatible embedding profile")
              Check(standing.sessions.pending == 0, "embedding-change", Application.embeddingChange(standing.sessions.embedded, standing.sessions.pending))
              (StoredVector.Piece, profile.embedding.dimensions)
            }
          })
          check()
          result -> sampledEpochs
        }} finally open = false
      } finally active.remove()
      outside()
      if (cards) {
        val amounts = charges.result()
        (if (amounts.isEmpty) List(0L) else amounts).foreach { bytes => budget.admit(bytes); outside() }
      }
      // Admission runs outside the snapshot and can itself commit a revocation. Read both counters
      // together in a fresh snapshot; an ordinary publication switch advances neither counter.
      val current = storage.reading(epochs)
      outside()
      Check(current.indexing == observed.indexing, "unavailable", AccessEpochs.indexingChanged)
      Check(current.security == observed.security, "authorization-changed", "access changed during Archive read")
      answer
    } catch {
      case e: RetrievalError => e.reason match {
        case Some(UnavailableReason.DeadlineExceeded) => throw DomainError("deadline", e.detail)
        case Some(reason) => throw DomainError("unavailable", reason.text)
        case None if e.code == "invalid" || e.code == "read-budget" => throw DomainError(e.code, e.detail)
        case None => mismatch()
      }
      case e: StorageFailure if e.failureClass == StorageFailureClass.DeadlineExceeded => throw DomainError("deadline", "MongoDB Archive statement deadline exceeded")
    }
  }
  private def bounded(left: FiniteDuration): FiniteDuration = {
    Check(left.toMillis >= 1L, "deadline", "MongoDB Archive read deadline exceeded")
    left.toMillis.millis
  }
}

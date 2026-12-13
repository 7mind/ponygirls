package chronicle.storage.clickhouse

import chronicle.*
import chronicle.ManifestArchiveInterfaces.*
import java.time.Clock
import java.util.UUID
import ponygirls.clickhouse.{Found, KeyRange, ReadView, Record, Row, SnapshotQuery, StagedRow, StagedTable}
import ponygirls.retrieval.{EpochSeconds, MemberRef, MembersRequest, Ranked, RankRequest, ReadDeadline, RetrievalError, RetrievalReads, RetrievalScope, UnavailableReason, ValueCorpus}
import scala.concurrent.duration.*

private[clickhouse] object ManifestArchiveClickHouseJoined {
  type Rank = (RetrievalReads, RankRequest, Option[QualifyingIds], List[Double]) => Ranked
  trait Observer {
    def retrieval(scope: RetrievalScope, deadline: ReadDeadline, ids: Option[QualifyingIds]): Unit = ()
    def fetched(id: UUID): Unit = ()
  }
  object Silent extends Observer

  private val active = new ThreadLocal[java.lang.Boolean]
  private val cardStatement = ArchiveSearchPolicy.statementDeadlineMillis.millis

  def notNested(): Unit = {
    if (active.get() != null) throw new IllegalStateException("nested Archive read")
  }
  def borrowed[A](work: => A): A = {
    notNested()
    active.set(java.lang.Boolean.TRUE)
    try work finally active.remove()
  }

  private final case class AuthorityEpochs(security: Long, indexing: Long)
  // Exact keys of the epoch kind. Capture the two counters in the same native snapshot.
  private def epochs(view: ReadView): AuthorityEpochs = AuthorityEpochs(Epochs.security(view), Epochs.indexing(view))

  private final class Allowance(deadline: ManifestArchiveDeadline, cards: Boolean, statement: FiniteDuration) {
    private val thread = Thread.currentThread()
    private var open = true
    def close(): Unit = open = false
    def pageLeft: FiniteDuration = {
      if (Thread.currentThread() != thread || !open) throw new IllegalStateException("Archive read used outside its callback")
      val millis = deadline.leftNanos.nanos.toMillis
      Check(millis > 0L, "deadline", "Archive read deadline exceeded")
      millis.millis
    }
    def within: FiniteDuration = if (cards) pageLeft.min(cardStatement) else pageLeft
    def remaining(): Option[FiniteDuration] = Some(within)
    def checked[A](read: => A): A = {
      pageLeft
      val result = read
      pageLeft
      result
    }
    // Point/range calls have no statement override on ReadView. Check the page allowance on both
    // sides; selects (including all standing projections) also receive the native statement allowance.
    def view(raw: ReadView): ReadView = new ReadView {
      def head: Long = checked(raw.head)
      def stamp: Long = checked(raw.stamp)
      def maxAnswerBytes: Long = checked(raw.maxAnswerBytes)
      def get(kind: String, key: String): Option[Row] = checked(raw.get(kind, key))
      def range(range: KeyRange): Vector[Row] = checked(raw.range(range))
      def getAll(keys: Seq[(String, String)], ranges: Seq[KeyRange]): Found = checked(raw.getAll(keys, ranges))
      def staged(table: StagedTable, namespace: String, source: String, stage: String, from: Long, limit: Int): Vector[StagedRow] =
        checked(raw.staged(table, namespace, source, stage, from, limit))
      def select[A](query: SnapshotQuery)(decode: Record => A): Vector[A] = checked {
        val left = within.min(statement)
        raw.select(query.copy(within = Some(query.within.fold(left)(_.min(left)))))(decode)
      }
    }
  }
}

/** Dark assembly. All Archive operations materialize against one borrowed ordinary-publication snapshot. */
private[clickhouse] final class ManifestArchiveClickHouseJoined(storage: ClickHouseStorage, units: ClickHouseSearchUnits,
    deployed: IndexProfile, settings: SearchDoor.SharedIndex, clock: Clock, ticker: () => Long,
    dispatch: ManifestArchiveClickHouseJoined.Rank, observer: ManifestArchiveClickHouseJoined.Observer) extends Joined {
  import ManifestArchiveClickHouseJoined.*
  import ChronicleKinds.{Profile, Space, Target}
  import ManifestArchiveClickHouseHydration.mismatch

  def this(storage: ClickHouseStorage, units: ClickHouseSearchUnits, deployed: IndexProfile, settings: SearchDoor.SharedIndex, clock: Clock) =
    this(storage, units, deployed, settings, clock, () => System.nanoTime(), ManifestArchiveRanks.rank, ManifestArchiveClickHouseJoined.Silent)

  Check(settings.scan == SearchDoor.Scan.Exact && units.publicationProfile == SearchUnits.profile(deployed),
    "config", "the ClickHouse Archive needs joined exact Manifest reads for its deployed profile")

  protected def read[A](reader: String, page: Page, budget: ReadBudget)(work: ReadUnit => A): A = {
    notNested()
    val deadline = new ManifestArchiveDeadline(settings.within, ticker)
    val cards = page.surface == Surface.Cards
    try {
      val (answer, observed, charge) = units.readSnapshot { (native, account, pieces, heads) => borrowed {
        val allowance = new Allowance(deadline, cards, storage.limits.statement)
        try {
          Check(allowance.checked(account.enabled(reader)), "unauthorized", "reader disabled")
          val view = allowance.view(native)
          val before = epochs(view)
          val sampled = EpochSeconds.fromInstant(clock.instant())
          var bytes = 0L
          val measured = if (!cards) ReadBudget.unrestricted else ArchiveSearchPolicy.budget(ReadBudget.admitted(new ReadAdmission {
            def consume(amount: Long): Unit = bytes = ReadSources.sum(List(bytes, amount))
          }))
          val nativeHydration = new ManifestArchiveClickHouseHydration(view, reader, storage.indexingPolicy, pieces, heads,
            allowance.remaining, measured, observer.fetched)
          val nativeFields = new ManifestArchiveClickHouseFields(view, reader, page, storage.indexingPolicy, allowance.remaining)
            .operations(nativeHydration, measured)
          val facts = new ManifestArchiveClickHouseFields.FactAdmission
          // The delegates themselves are also guarded by this view and their remaining-allowance callback.
          val reading = new ReadUnit {
            def fields: Fields = allowance.checked(fieldsOps)
            def hydration: Hydration = allowance.checked(hydrationOps)
            def now: EpochSeconds = allowance.checked(sampled)
            def remaining: ReadDeadline = ReadDeadline.Within(allowance.within)
            def members[B](request: MembersRequest, initial: B)(append: (B, MemberRef) => B): B = allowance.checked {
              val bounded = request.copy(deadline = remaining)
              observer.retrieval(request.scope, bounded.deadline, None)
              val index = if (request.corpus == ValueCorpus.Heads) heads else pieces
              index.members(bounded, initial) { (acc, ref) =>
                allowance.pageLeft
                facts.member(ref)
                append(acc, ref)
              }
            }
            def rank(request: RankRequest, ids: Option[QualifyingIds], vector: List[Double]): Ranked = allowance.checked {
              val bounded = request.copy(deadline = remaining)
              observer.retrieval(request.scope, bounded.deadline, ids)
              val result = dispatch(pieces, bounded, ids, vector)
              result.refs.foreach(facts.ranked)
              result
            }
            def semantic(): (StoredVector, Int) = allowance.checked(standing(view, reader))

            private val fieldsOps = new Fields {
              def browse() = allowance.checked(nativeFields.browse())
              def qualifyingIds(expression: ArchiveExpression) = allowance.checked(nativeFields.qualifyingIds(expression))
              def finishList(facts: Facts) = allowance.checked(nativeHydration.proving(nativeFields.finishList(facts)))
              def finishClauses(facts: Facts) = allowance.checked(nativeHydration.proving(nativeFields.finishClauses(facts)))
            }
            private val hydrationOps = new Hydration {
              def bind(address: Address) = allowance.checked(nativeHydration.bind(address))
              def piece(ref: Bound) = allowance.checked(nativeHydration.piece(ref))
            }
          }
          val result = allowance.checked(work(reading))
          (result, before, bytes)
        } finally allowance.close()
      }}
      deadline.leftNanos
      if (cards) budget.admit(charge)
      deadline.leftNanos
      // Caller admission can itself revoke sharing or consent. Ordinary publication switches
      // do not move these counters and must not replace the already materialized row or witness.
      val current = storage.reading { view =>
        val allowance = new Allowance(deadline, cards, storage.limits.statement)
        try epochs(allowance.view(view)) finally allowance.close()
      }
      deadline.leftNanos
      Check(current.indexing == observed.indexing, "unavailable", AccessEpochs.indexingChanged)
      Check(current.security == observed.security, "authorization-changed", "access changed during Archive read")
      answer
    } catch {
      case RetrievalError(_, _, Some(UnavailableReason.DeadlineExceeded)) => throw DomainError("deadline", "Archive retrieval deadline exceeded")
      case RetrievalError(_, _, Some(reason)) => throw DomainError("unavailable", reason.text)
      case RetrievalError(code, detail, None) if code == "invalid" || code == "read-budget" => throw DomainError(code, detail)
      case _: RetrievalError => mismatch()
      case error if StorageFailure.classOf(error).contains(StorageFailureClass.DeadlineExceeded) =>
        throw DomainError("deadline", "Archive read statement deadline exceeded")
    }
  }

  private def standing(view: ReadView, reader: String): (StoredVector, Int) = {
    def unverified(): Nothing = throw DomainError("unavailable", "index profile has no verified descriptor")
    def verified[A](read: => A): A = try read catch {
      case error: StorageFailure if error.failureClass == StorageFailureClass.Fault && error.state.contains("stored-row") => unverified()
    }
    // Preference, target, registered profile and space descriptors use exact keys, not a registry scan.
    def space(id: String): EmbeddingSpaceDescriptor = verified {
      view.get(Space.name, Space.key(id)).map(SpaceRow.checked).getOrElse(unverified())
    }
    if (OwnerAccess.indexing(view, reader, storage.indexingPolicy).allowed) {
      val own = verified {
        view.get(Target.name, Target.key(reader)).map(TargetRow.checked(_)._2.profile)
          .flatMap(id => view.get(Profile.name, Profile.key(id))).map(ProfileRow.checked)
          .filter(row => IndexPolicy.values.exists(_.toString == row.policy)).getOrElse(unverified())
      }
      space(own.space)
    }
    val configured = space(deployed.embedding.id)
    Check(configured == deployed.embedding, "unavailable", "configured embedding space descriptor differs from the deployment")
    val visible = verified(new ClickHouseEmbeddingStanding(storage, deployed).on(view).visible(reader))
    Check(!visible.unknown, "unavailable", "visible publications or owner targets have an unknown or incompatible embedding profile")
    Check(visible.sessions.pending == 0, "embedding-change", Application.embeddingChange(visible.sessions.embedded, visible.sessions.pending))
    (StoredVector.Piece, configured.dimensions)
  }
}

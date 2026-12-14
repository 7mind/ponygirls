package chronicle.storage.clickhouse

import chronicle.{ChronicleIndexing, DomainError, IndexProfileCatalog, PiecesFill, PiecesPreparationJournal, PublicationPieces, SearchFill, SearchPolicy,
  SearchUnits, SearchVerify, SessionProjection}
import java.util.UUID
import ponygirls.clickhouse.ReadView
import ponygirls.retrieval.*
import ponygirls.retrieval.clickhouse.{ClickHouseRetrieval, ManifestCollectionTables}

/** Dark ordinary verifier. Never prepares a namespace and never takes a writer or serving admission fence. */
private[clickhouse] final class ClickHouseSearchVerify(storage: ClickHouseStorage, catalog: IndexProfileCatalog) extends SearchVerify.Lane {
  import ChronicleKinds.{Target as OwnerTargetKind, *}
  import ClickHouseSearchVerifyRows as Rows
  import PiecesPreparationJournal.{Key, Receipt, State as JournalState}
  import PublicationPieces.*
  import SearchVerify.*

  private val units = new ClickHouseSearchUnits(storage, catalog.preferred)
  private val profile = SearchUnits.profile(catalog.preferred)
  private val bindings = List(
    new ClickHouseRetrieval(SessionProjection.piecesNamespace, Some(profile), SearchPolicy.candidatesPerLeg, None, RetrievalLayout.Manifest),
    new ClickHouseRetrieval(SessionProjection.headsNamespace, None, SearchPolicy.candidatesPerLeg, None, RetrievalLayout.Manifest))

  def preflight(): Unit = units.readSnapshot { (view, _, _, _) =>
    if (!view.get(Layout.name, LayoutKey).flatMap(LayoutRow.version).contains(LayoutVersion))
      throw DomainError("migration-required", Epochs.unprepared)
    Epochs.security(view)
    Epochs.indexing(view)
    val deployed = catalog.preferred
    if (!view.get(Profile.name, Profile.key(deployed.profile)).exists(ProfileRow.same(_, deployed)) ||
      !view.get(Space.name, Space.key(deployed.embedding.id)).exists(SpaceRow.same(_, deployed))) unproved()
    // This inventory requires both actual rule rows and the configured tables, not merely a layout tag.
    ManifestCollectionTables.in(view, bindings)
    ()
  }

  val accountOrder: Ordering[String] = Rows.accountOrder
  override val edgeOrder: Ordering[AdmissionEdge] = Rows.edgeOrder

  def read[A](work: Reading => A): A = units.readSnapshot { (view, accounts, pieces, heads) =>
    val journal = ClickHousePiecesJournal.read(view)
    def history(key: Key): Vector[PiecesPreparationJournal.Attempt] = {
      val held = journal.history(key)
      if (held.exists(_.key != key)) unproved()
      held
    }

    work(new Reading {
      // The reverse walk reads one inventory page before asking expected about its sources. Keep only
      // its pin/count pairs in this borrow, so the three-way check does not need another sweep or payload read.
      private var inventory = Map.empty[String, (ManifestPin, Int)]
      private val inspectingPieces: RetrievalReads = new RetrievalReads {
        export pieces.{accepted, requireCurrent, search, rank, members, visible, outstanding, values, facets}
        override def layout: RetrievalLayout = pieces.layout
        override def admissionAccounts(after: Option[String], limit: Int): AdmissionPage[String] = pieces.admissionAccounts(after, limit)
        override def admissionMemberships(after: Option[AdmissionEdge], limit: Int): AdmissionPage[AdmissionEdge] = pieces.admissionMemberships(after, limit)
        override def incarnation(id: String): Incarnation = pieces.incarnation(id)
        override def manifestHead(id: String): Option[ManifestHead] = pieces.manifestHead(id)
        override def stageStatus(token: StageToken): StageStatus = pieces.stageStatus(token)
        override def collectionCheckpoint: Long = pieces.collectionCheckpoint
        override def collectionBacklog: CollectionBacklog = pieces.collectionBacklog
        override def manifestRecords(after: Option[String], limit: Int): List[ManifestRecord] = {
          val page = pieces.manifestRecords(after, limit)
          inventory = page.iterator.map(record => record.source -> (record.head.pin, record.chunkCount)).toMap
          page
        }
        override def manifestPieces(id: String, pin: ManifestPin, first: Int, count: Int): Vector[ManifestPiece] = pieces.manifestPieces(id, pin, first, count)
        override def publishedVectors(id: String, pin: ManifestPin, first: Int, count: Int, deadline: ReadDeadline)(proof: HeldProof): PublishedVectors =
          pieces.publishedVectors(id, pin, first, count, deadline)(proof)
      }
      val publication: PublicationPieces = new VerificationReader(view, pieces, history)
      def sources(after: Option[UUID]): List[SearchFill.Source] = Rows.sources(view, after)
      def source(id: UUID): Option[SearchFill.Source] = Rows.source(view, id)
      def headDiffers(row: SearchFill.Source): Boolean = {
        if (!row.tombstone) {
          val src = view.get(Src.name, Src.key(row.id)).map(SrcRow.value).getOrElse(unproved())
          if (revision(view, row.id, row.revision).epoch != src.epoch) unproved()
        }
        SearchFill.differs(row, pieces, heads)
      }
      def expected(row: SearchFill.Source): PiecesFill.Expectation = {
        val generation = row.published.map(header(view, row.id, _))
        val current = generation.map { gen =>
          val rev = revision(view, row.id, gen.revision)
          val target = Option.when(accounts.enabled(row.owner)) {
            view.get(OwnerTargetKind.name, OwnerTargetKind.key(row.owner)).map(TargetRow.checked).map(_._2).getOrElse(unproved())
          }
          val policy = OwnerAccess.indexing(view, row.owner, storage.indexingPolicy)
          PiecesFill.Publication(row.owner, gen.id, gen.revision, Some(rev.binding), gen.profile, readable(view, gen), target,
            ChronicleIndexing.Eligibility(policy.allowed, policy.epoch))
        }
        def boundHistory(key: Key): Vector[PiecesPreparationJournal.Attempt] = {
          val held = history(key)
          if (held.exists { a =>
            val p = current.getOrElse(unproved())
            val binding = a.binding
            val wrongReceipt = a.receipt.exists {
              case Receipt.Installed(_) => a.state != JournalState.Sealed || !binding.indexed.exists(_.incarnation.live)
              case Receipt.NotIndexed(detached, remaining) =>
                a.state != JournalState.NotIndexable || a.reason.isEmpty || remaining.epoch < 0L || detached.exists { old =>
                  !old.incarnation.live || old.incarnation.epoch < 0L || remaining.live || old.incarnation.epoch != remaining.epoch - 1L
                }
            }
            binding.owner != p.owner || binding.profile != p.profile || binding.revision != p.revision ||
              !p.revisionBinding.contains(binding.revisionBinding) || wrongReceipt
          }) unproved()
          held
        }
        val answer = PiecesFill.expected(row.id, PiecesFill.Authority(current, publication, profile, catalog, boundHistory), RetrievalUnit.MaxManifestPieces)
        // Leave receipt/Manifest disagreements to the ordinary receipt finding. Even if they agree,
        // their declared extent must agree with the native header before the reverse walk can certify it.
        for {
          gen <- generation
          receipt <- answer.installed
          if inventory.get(row.id.toString).contains((receipt.pin, receipt.count))
        } if (gen.pieces != receipt.count) unproved()
        // A bad receipt life is a stable receipt finding, not permission to read content in that life.
        val canRead = answer.readable && answer.installed.forall { i =>
          val life = pieces.incarnation(row.id.toString)
          life.live && i.incarnation.contains(life)
        }
        answer.copy(readable = canRead)
      }
      def index(namespace: Namespace): RetrievalReads = namespace match {
        case Namespace.Heads => heads
        case Namespace.Pieces => inspectingPieces
      }
      def enabled(after: Option[String], limit: Int): Vector[String] = Rows.enabled(view, after, limit)
      def memberships(after: Option[AdmissionEdge], limit: Int): Vector[AdmissionEdge] = Rows.memberships(view, after, limit)
    })
  }

  private def unproved(): Nothing = throw DomainError("search-verify-unproved", "ordinary ClickHouse publication evidence is missing or inconsistent")

  private def revision(view: ReadView, source: UUID, number: Int): ClickHousePublicationPiecesRows.Revision =
    ClickHousePublicationPiecesRows.revision(view, new ClickHousePublicationPiecesRows.Work, source, number).getOrElse(unproved())

  private def readable(view: ReadView, g: StoredGeneration): Boolean = g.current && !CohortRetirement.retired(view, g)

  private def header(view: ReadView, source: UUID, generation: UUID): StoredGeneration = {
    val s = view.get(Src.name, Src.key(source)).map(SrcRow.value).filter(s => !s.tombstone && s.published.exists(_.generation == generation))
      .getOrElse(stale())
    view.get(Gen.name, GenRow.key(source, generation)).map(GenRow.value)
      .filter(g => g.source == source && g.id == generation && g.published && g.pointer == s.published.get && g.revision <= s.head && g.pieces >= 0)
      .getOrElse(unproved())
  }

  private final class VerificationReader(view: ReadView, index: RetrievalReads, history: Key => Vector[PiecesPreparationJournal.Attempt])
      extends PublicationPieces {
    private val native = new ClickHousePublicationPieces(view, storage.indexingPolicy, storage.knownProfiles)

    private var observed = Option.empty[(Target.Verify, PiecesFill.Installation)]

    private def pinned(target: Target.Verify): PiecesFill.Installation = observed.filter(_._1 == target).map(_._2).getOrElse {
      val source = target.session.toString
      val current = index.manifestHead(source).getOrElse(stale())
      val installed = history(Key(target.session, target.generation)).reverseIterator.flatMap { attempt =>
        attempt.receipt.collect { case Receipt.Installed(pin) =>
          PiecesFill.Installation(pin, attempt.binding.count, attempt.binding.indexed.map(_.incarnation))
        }
      }.nextOption().getOrElse(unproved())
      val life = index.incarnation(source)
      if (installed.pin != current.pin || !life.live || !installed.incarnation.contains(life)) unproved()
      observed = Some(target -> installed)
      installed
    }

    private def stillNamed[A](target: Target.Verify)(work: => A): A = try work catch {
      // A stale native witness is movement only when the pointer moved. With the pointer unchanged,
      // a missing live-generation, version or retirement proof must not become a clean moving count.
      case e: DomainError if e.code == "stale-publication" =>
        header(view, target.session, target.generation)
        unproved()
    }

    def plan(target: Target): Plan = target match {
      case Target.Fill(id, generation) =>
        // PiecesFill.expected only needs the header count here. Do not ask the fill reader to audit the tail.
        val verify: Target.Verify = Target.Verify(id, generation)
        stillNamed(verify)(native.plan(verify))
      case verify: Target.Verify =>
        val plan = stillNamed(verify)(native.plan(verify))
        val installed = pinned(verify)
        // A receipt reread after the reverse page must still bind the native count. A pin alone is not that proof.
        if (installed.count != plan.count) unproved()
        plan.copy(state = new Witness(verify, plan, installed))
      case _ => unproved()
    }

    private def checked(plan: Plan): Witness = plan.state match {
      case w: Witness if plan.target == w.target =>
        if (pinned(w.target) != w.installed) unproved()
        w
      case _ => unproved()
    }

    def recheck(plan: Plan): Unit = {
      val w = checked(plan)
      stillNamed(w.target)(native.recheck(w.nativePlan))
    }
    def pieces(plan: Plan, first: Int, limit: Int, selection: Selection): Vector[Piece] = {
      val w = checked(plan)
      stillNamed(w.target)(native.pieces(w.nativePlan, first, limit, selection))
    }
    def tags(plan: Plan, after: Option[String], limit: Int): TagPage = unproved()
    def facts(plan: Plan): Facts = unproved()
    def vectorForm(plan: Plan): ManifestVectorForm = native.vectorForm(checked(plan).nativePlan)
  }

  private final class Witness(val target: Target.Verify, val nativePlan: Plan, val installed: PiecesFill.Installation) extends State
}

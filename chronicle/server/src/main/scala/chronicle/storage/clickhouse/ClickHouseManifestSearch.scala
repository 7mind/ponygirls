package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.{ContentView, SearchHit}
import io.circe.Json
import java.time.Clock
import java.util.UUID
import ponygirls.clickhouse.{Parameter, ReadView, SnapshotQuery, SnapshotTable}
import ponygirls.retrieval.{DescriptionToken, ManifestHead, RetrievalReads, SealProgress, StageProgress, StageToken}
import scala.concurrent.duration.FiniteDuration

/** Dark pieces-only MCP reader. The standing supplied by the caller must borrow this view, not open another unit. */
private[clickhouse] final class ClickHouseManifestSearch(storage: ClickHouseStorage, units: ClickHouseSearchUnits, deployed: IndexProfile,
    standingOn: ReadView => EmbeddingStanding, within: FiniteDuration, clock: Clock, fetched: String => Unit) extends ManifestSearch(within, clock) {
  import ChronicleKinds.*
  import ClickHouseManifestPayload.{bounded, evidence, one, requireProof}
  import ManifestSearch.*
  import PiecesPreparationJournal.{Key, Origin, Receipt, State}

  Check(units.publicationProfile == SearchUnits.profile(deployed), "config", "pieces reader deployment differs from the pieces index")

  protected def joined[A](budget: ReadBudget)(work: Snapshot => A): A = bounded {
    units.readJoined { (view, _, pieces, _) => work(new Reading(view, pieces, budget)) }
  }

  private final class Reading(view: ReadView, val pieces: RetrievalReads, budget: ReadBudget) extends Snapshot {
    private val policy = storage.indexingPolicy
    private val bound = Option.when(budget != ReadBudget.Unrestricted)(storage.limits.admittedStatement)
    private val work = new ClickHouseManifestPayload.Work(view, bound)
    private lazy val standing = standingOn(view)
    private val journal = ClickHousePiecesJournal.read(view)
    private lazy val restored = new ClickHouseRestoredPublicationRead(view, () => bound)
    private final case class Selected(source: StoredSource, gen: StoredGeneration, revision: ClickHouseManifestPayload.Revision)
    private val selected = scala.collection.mutable.LinkedHashMap.empty[Ref, Selected]
    // The pin markers of every selected hit, read together where the first hit's retirement is first proved: all the
    // hits are bound by then, in the order their views are checked. A hit bound later is read by itself.
    private lazy val markers = new ClickHouseManifestPayload.Together(selected.valuesIterator.flatMap(at => ClickHouseManifestPayload.markerKey(at.gen)).toVector,
      keys => view.getAll(keys, Vector.empty), view.get)
    private val slots = scala.collection.mutable.Map.empty[Ref, ClickHouseManifestPayload.Slot]

    override def values[A](read: RetrievalReads => List[A]): List[A] = {
      val result = read(pieces)
      fetched("values")
      result
    }

    private def access(reader: String): Option[OwnerAccess.Relation] = Option.when(Keys.fits(reader)) {
      val found = view.getAll(Vector(User.name -> User.key(reader), OwnerAccess.preference(reader)), Vector(OwnerAccess.firstGroups(reader)))
      Option.when(found.rows.head.map(UserRow.value).exists(_.enabled)) {
        OwnerAccess.Relation(reader, found.ranges.head.nonEmpty, OwnerAccess.indexing(found.rows(1), policy), policy)
      }
    }.flatten

    def resolve(reader: String, asked: SessionScope): Set[UUID] = access(reader).fold(Set.empty[UUID]) { relation =>
      SearchStatements.resolved(relation, asked.sessionIds.distinct, asked.producerSessionIds.distinct, facts = false, SessionScopePolicy.resolutionRows, bound)
        .fold(Set.empty[UUID]) { (query, read) => one(view.select(query)(read))._1.toSet }
    }

    /** Query native serving pointers just for the legacy-format veto. Even a publication absent from pieces must
      * still refuse this read if it is visible and stale. Neither heads nor legacy search supply any buckets. */
    def requireCurrent(reader: String): Unit = access(reader).foreach { relation =>
      if (relation.own.allowed || relation.shared) {
        val query = SnapshotQuery(s"""SELECT toUInt8(count() > 0) AS stale FROM (
          | SELECT 1 FROM generations WHERE s1 = '${GenRow.Published}' AND NOT JSONExtractBool(body,'retired')
          | AND JSONExtractString(body,'format') NOT IN ${GenerationRows.formatsSql}
          | AND key IN (SELECT concat(s.key,'/',JSONExtractString(s.body,'published','generation')) FROM sources AS s
          |   WHERE NOT JSONExtractBool(s.body,'tombstone') AND s.key IN (SELECT substring(key,-36) FROM owned WHERE ${relation.admission("key", indexed = true)}))
          | AND key NOT IN (SELECT marker FROM
          |   (SELECT key AS marker, concat(substring(key,1,37),JSONExtractString(body,'root')) AS root_key,
          |     JSONExtractString(body,'ticket') AS ticket FROM retirements) AS m
          |   ALL INNER JOIN generations AS g ON g.key = m.root_key WHERE g.s1 = '${GenRow.Published}'
          |     AND JSONExtractRaw(g.body,'version') = '0' AND JSONExtractRaw(g.body,'parent') = 'null'
          |     AND JSONExtractString(g.body,'lineage') = substring(g.key,-36) AND notEmpty(m.ticket) AND JSONExtractString(g.body,'publishedBy') = m.ticket)
          | LIMIT 1)""".stripMargin, List(relation.table("owned", SrcBy), SnapshotTable("sources", Src.name, ""),
          SnapshotTable("generations", Gen.name, ""), SnapshotTable("retirements", PinRetirement.name, "")) ++ relation.tables(indexed = true), relation.parameters, bound)
        Check(one(view.select(query)(_.whole("stale"))) == 0L, "unavailable", "a visible publication is not in the current passage format")
      }
    }

    private def enabled(reader: String): Unit = Check(Keys.fits(reader) && Users.get(view, reader).exists(_.enabled), "unauthorized", "owner disabled")
    def progress(reader: String): EmbeddingProgress = { enabled(reader); standing.visible(reader).sessions }
    private def unverified(): Nothing = throw DomainError("unavailable", "index profile has no verified descriptor")
    private def verified[A](read: => A): A = try read catch {
      case error: StorageFailure if error.failureClass == StorageFailureClass.Fault && error.state.contains("stored-row") => unverified()
    }
    private def verifiedSpace(id: String): EmbeddingSpaceDescriptor = {
      Check(Keys.fits(id), "unavailable", "index profile has no verified descriptor")
      val row = view.get(Space.name, Space.key(id)).getOrElse(unverified())
      verified(SpaceRow.checked(row))
    }
    def semantic(reader: String): (StoredVector, Int) = {
      enabled(reader)
      if (OwnerAccess.indexing(view, reader, policy).allowed) {
        val registered = view.get(Target.name, Target.key(reader)).map(row => verified(TargetRow.value(row))._2.profile)
          .filter(Keys.fits).flatMap(id => view.get(Profile.name, Profile.key(id)))
          .map(row => verified(ProfileRow.checked(row))).filter(row => IndexPolicy.values.exists(_.toString == row.policy))
          .getOrElse(unverified())
        verifiedSpace(registered.space)
      }
      val space = verifiedSpace(deployed.embedding.id)
      Check(space == deployed.embedding, "unavailable", "configured embedding space descriptor differs from the deployment")
      val visible = standing.visible(reader)
      Check(!visible.unknown, "unavailable", "visible publications or owner targets have an unknown or incompatible embedding profile")
      Check(visible.sessions.pending == 0, "embedding-change", Application.embeddingChange(visible.sessions.embedded, visible.sessions.pending))
      (StoredVector.Piece, space.dimensions)
    }

    def bind(reader: String, session: UUID, chunk: UUID, slot: Int, head: ManifestHead, score: Double): Ref = {
      val (source, _, allowed) = try evidence(Reads.source(view, reader, session, policy)) catch {
        case error: DomainError if error.code == "not-found" => mismatch()
      }
      val pointer = Reads.published(source, allowed).filter(p => source.id == session && p.revision > 0 && p.revision <= source.head).getOrElse(mismatch())
      val gen = evidence(CohortRetirement.generation(view, session, pointer.generation)).getOrElse(mismatch())
      requireProof(gen.source == session && gen.id == pointer.generation && gen.published && (gen.flat || gen.version.exists(_ >= 0)) &&
        gen.pointer == pointer && slot >= 0 && slot < gen.pieces)
      val life = pieces.incarnation(session.toString)
      val key = Key(session, gen.id)
      val attempt = ClickHouseRestoredPublicationRead.ordinary(key, evidence(journal.latest(key)), life, head)
      // A restored publication proves its birth and its published revision apart. Their two rows come in the
      // one statement that an ordinary hit spends on its published revision, so that a re-published hit costs
      // the page no more than any other and leaves its body allowance whole.
      val held = if (attempt.isEmpty && gen.revision != 1) ClickHouseManifestPayload.revisionRows(work,
        Vector(ClickHouseManifestPayload.RevisionKey(session, 1), ClickHouseManifestPayload.RevisionKey(session, gen.revision))) else Map.empty
      val revision = held.getOrElse(ClickHouseManifestPayload.RevisionKey(session, gen.revision).key, ClickHouseManifestPayload.revision(work, session, gen.revision))
      val ref = Ref(session, ContentView(gen.revision, Some(gen.id)), chunk, slot, score)
      attempt match {
        case Some(attempt) =>
          val binding = attempt.binding
          val indexed = binding.indexed.getOrElse(mismatch())
          val pin = head.pin
          val token = StageToken(SessionProjection.piecesNamespace, session.toString, life, pin.version, pin.id)
          val expected = StageProgress(gen.pieces, indexed.digest)
          val publication = binding.origin match {
            case Origin.Claimed(job, run, _, _) => gen.publishingJob.contains(job) && gen.publishingRun.contains(run) && gen.parent.forall(binding.pointer.contains)
            case Origin.PublishedFill => binding.pointer.contains(gen.id)
          }
          requireProof(life.live && life.epoch >= 0 && indexed.incarnation == life && indexed.form == gen.pieceForm &&
            attempt.key == Key(session, gen.id) && attempt.state == State.Sealed && attempt.reason.isEmpty && publication &&
            binding.owner == source.owner && binding.count == gen.pieces &&
            binding.revision == gen.revision && revision.binding == binding.revisionBinding.toString && binding.profile == gen.profile &&
            attempt.receipt.contains(Receipt.Installed(pin)) && attempt.version.contains(pin.version) && attempt.stage.contains(token) &&
            attempt.description.contains(DescriptionToken(token.namespace, token.source, life, attempt.request)) &&
            attempt.pairs == indexed.pairCount && attempt.appended == expected && attempt.checked == gen.pieces)
          val status = pieces.stageStatus(token)
          requireProof(status.installed.contains(pin) && status.verification.contains(SealProgress(gen.pieces, true)) && status.appended == expected)
          ClickHouseManifestPayload.lineage(view, gen)
        case None =>
          val installation = restored.authenticate(source, gen, life, head,
            n => if (n == gen.revision) revision else held.getOrElse(ClickHouseManifestPayload.RevisionKey(session, n).key, mismatch()))
          // Bind the physical locator before the neutral reader admits any hit references or payload.
          slots(ref) = restored.slot(work, source, gen, ref, installation)
      }
      selected(ref) = Selected(source, gen, revision)
      ref
    }

    def checkView(reader: String, ref: Ref): Unit = {
      val at = selected(ref)
      budget.admit(Reads.viewCharge(at.source, allowed = true))
      Check(!evidence(ClickHouseManifestPayload.retired(view, at.gen)(markers.get)), "indexed-view-retired", "indexed content view was retired by an explicit rebuild")
      Check(at.gen.current, "unavailable", "indexed content view is not in the current passage format")
      val _ = slots.getOrElseUpdate(ref, ClickHouseManifestPayload.slot(view, work, at.source, at.gen, ref))
    }

    def payloadBytes(reader: String, refs: List[Ref]): Long = ReadSources.sum(refs.map { ref =>
      val at = selected(ref)
      val id = ReadBudget.bytes(Json.obj("id" -> Json.fromString(ref.chunk.toString), "value" -> Json.Null)) - ReadBudget.bytes(Json.obj("value" -> Json.Null))
      ReadSources.sum(List(at.revision.cost, RevRow.description(0L, at.source.owner, at.source.head, Some(ref.view.revision)), id, slots(ref).cost))
    })

    def fetch(reader: String, refs: List[Ref]): List[SearchHit] = {
      work.bodies(refs.iterator.flatMap(ref => Iterator(selected(ref).revision.bytes, slots(ref).bytes)))
      refs.map { ref =>
        val at = selected(ref)
        fetched("description")
        val rev = ClickHouseManifestPayload.description(work, ref.session, ref.view.revision)
        requireProof(rev.binding.toString == at.revision.binding && RevRow.described(rev.request) == at.revision.cost)
        fetched("chunk")
        val chunk = ClickHouseManifestPayload.chunk(work, at.source, slots(ref))
        requireProof(chunk.id == ref.chunk && chunk.sessionId == ref.session)
        SearchHit(Reads.info(at.source, ref.view, rev, allowed = true), List(chunk.copy(score = ref.score)), ref.score)
      }
    }
  }
}

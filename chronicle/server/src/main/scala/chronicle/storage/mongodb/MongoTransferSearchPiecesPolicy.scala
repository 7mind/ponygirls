package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.{GenerationRows, PiecesPreparation, SearchUnits, SessionProjection}
import chronicle.storage.transfer.{ExportView, Refusal}
import chronicle.storage.transfer.Manifest.*
import java.time.Clock
import java.util.UUID
import ponygirls.auth.{IndexingPolicy as Consent, IndexingService, MemoryAccountStorage}
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.ReadUnit
import ponygirls.retrieval.*

private[mongodb] final class MongoTransferSearchPiecesPolicy(deploy: MongoTransfer.Deployment, bounds: Bounds) {
  import MongoTransferSearchHeadsRows.{description, fail, located, need}
  import MongoTransferSearchPiecesRows.*
  import MongoTransferSearchPiecesPolicy.*
  import MongoTransferArchiveNative.{Meter, point, revision, source}

  private val consent = Consent(deploy.indexingDefault, false, false)
  private val active = SearchUnits.profile(deploy.profiles.preferred)
  def decision(profile: String, current: Boolean, enabled: Boolean, allowed: Boolean, count: Long, reason: Option[Omission]): IndexPolicy =
    if (!PiecesPreparation.matchesSpace(deploy.profiles, active, profile)) IndexPolicy.Held(Hold.EmbeddingSpace)
    else if (!current) IndexPolicy.Held(Hold.StoredForm)
    else if (!enabled) IndexPolicy.Held(Hold.OwnerDisabled)
    else if (!allowed) IndexPolicy.Held(Hold.IndexingDisabled)
    else reason.orElse(Option.when(count > RetrievalUnit.MaxManifestPieces)(Omission.Count))
      .fold(IndexPolicy.Install)(IndexPolicy.MetadataOnly.apply)

  private final case class Source(owner: String, published: Option[UUID], tombstone: Boolean)
  private final case class Publication(profile: String, current: Boolean, count: Long, flat: Boolean)
  private final case class Census(accounts: Map[String, Boolean], preferences: MemoryAccountStorage,
    sources: Map[UUID, Source], publications: Map[GenerationId, Publication], installations: Map[IndexId, Long], reasons: Map[(UUID, UUID), Omission],
    remaining: Map[(UUID, UUID), IndexLife])
  private var last = Option.empty[(java.lang.ref.WeakReference[ExportView], Census)]
  private def census(view: ExportView, at: Key): IO[Census] = IO.defer {
    synchronized(last.collect { case (ref, data) if ref.get() eq view => data }) match {
      case Some(v) => IO.pure(v)
      case None =>
        val users = scala.collection.mutable.Map.empty[String, Boolean]
        val reasons = scala.collection.mutable.Map.empty[(UUID, UUID), Omission]
        val prefs = new MemoryAccountStorage(Clock.systemUTC())
        val sources = scala.collection.mutable.Map.empty[UUID, Source]
        val publications = scala.collection.mutable.Map.empty[GenerationId, Publication]
        val installed = scala.collection.mutable.Map.empty[IndexId, Long]
        val remaining = scala.collection.mutable.Map.empty[(UUID, UUID), IndexLife]
        val flat = scala.collection.mutable.Map.empty[UUID, GenerationId]
        var held = 0L
        def charge(bytes: Long): Unit = {
          held += bytes
          need(held <= bounds.bytes, at, Refusal.Limit)
        }
        def walk(k: Kind)(f: Record => Unit): IO[Unit] = MongoTransferPublicationImportFrozen.walk(view, k, bounds)(f)
        (walk(Kind.User) {
          case u: Record.User => charge(128L + utf8(u.id).size); users(u.id) = u.enabled
          case _ => fail(at, Refusal.InvalidRecord)
        } *> walk(Kind.Preference) {
          case a: Record.Account => charge(512L); prefs.imported(Vector(a.account))
          case _ => fail(at, Refusal.InvalidRecord)
        } *> walk(Kind.Source) {
          case r: Record.Source =>
            charge(128L + utf8(r.owner).size)
            sources(r.session) = Source(r.owner, r.published.filterNot(_ => r.tombstone), r.tombstone)
          case _ => fail(at, Refusal.InvalidRecord)
        } *> walk(Kind.Generation) {
          case r: Record.Generation if sources.get(r.id.session).exists(_.published.contains(r.id.id)) =>
            charge(128L + utf8(r.profile).size)
            if (r.lineage.isEmpty) flat(r.id.id) = r.id
            publications(r.id) = Publication(r.profile, !r.retired && r.format.exists(GenerationRows.formats.contains),
              r.lineage.fold(0L)(_.pieces), r.lineage.isEmpty)
          case _: Record.Generation => ()
          case _ => fail(at, Refusal.InvalidRecord)
        } *> IO.defer {
          if (flat.isEmpty) IO.unit else walk(Kind.Piece) {
            case p: Record.Piece => flat.get(p.id.origin).foreach { id =>
              val pub = publications(id)
              need(pub.count == p.id.ordinal, key(p), Refusal.InvalidDensity)
              publications(id) = pub.copy(count = pub.count + 1L)
            }
            case _ => fail(at, Refusal.InvalidRecord)
          }
        } *> walk(Kind.IndexInstallation) {
          case r: Record.IndexInstallation if r.id.namespace == namespace =>
            charge(128L + utf8(r.id.version).size)
            need(installed.put(r.id, r.incarnation).isEmpty, key(r), Refusal.Duplicate)
          case _: Record.IndexInstallation => ()
          case _ => fail(at, Refusal.InvalidRecord)
        } *> walk(Kind.IndexOmission) {
          case r: Record.IndexOmission =>
            charge(128L)
            need(reasons.put(r.session -> r.candidate, r.reason).isEmpty, key(r), Refusal.Duplicate)
            remaining(r.session -> r.candidate) = r.receipt.remaining
          case _ => fail(at, Refusal.InvalidRecord)
        }).map(_ => Census(users.toMap, prefs, sources.toMap, publications.toMap, installed.toMap, reasons.toMap, remaining.toMap)).flatTap { data => IO {
          synchronized { last = Some(new java.lang.ref.WeakReference(view) -> data) }
        }}
    }
  }
  def frozen(source: ExportView, r: Record.IndexExpectation): IO[Unit] = {
    val at = key(r)
    census(source, at).map { data =>
      val s = data.sources.getOrElse(r.session, fail(at, Refusal.MissingLink))
      need(r.owner.contains(s.owner) && r.publication == s.published, at, Refusal.MissingLink)
      val omission = s.published.flatMap(g => data.reasons.get(r.session -> g))
      val life = Incarnation(r.incarnation, r.live)
      // A standalone life can belong to discarded PostgreSQL preparation. Neither the archive alone
      // nor the expectation is authority to create it as a new target incarnation.
      need(life == Incarnation.Initial || s.tombstone || r.installation.exists(data.installations.contains) || omission.nonEmpty,
        at, Refusal.UnrepresentableStaging)
      s.published match {
        // A purged session: the owner's purge tombstoned the source, cleared its publication and detached each live life. What
        // the sealed record carries is the dead life and nothing else; no draft, pin or receipt can stand under it.
        case None if s.tombstone =>
          need(r.policy == IndexPolicy.Absent && r.profile.isEmpty && r.installation.isEmpty && r.description.isEmpty && !life.live &&
            life.epoch > Incarnation.Initial.epoch, at, Refusal.UnrepresentableStaging)
        case None => fail(at, Refusal.UnrepresentableStaging)
        case Some(g) =>
          // An advanced life of a kept session is the one its installation or its omission attests: the installation is live at that
          // epoch, or the omission's receipt leaves that life. No other advanced life of a kept session is carried.
          if (life != Incarnation.Initial) r.installation match {
            case Some(i) => need(r.live && data.installations.get(i).contains(r.incarnation), at, Refusal.ManifestMismatch)
            case None => need(data.remaining.get(r.session -> g).contains(IndexLife(r.incarnation, r.live)), at, Refusal.ManifestMismatch)
          }
          val pub = data.publications.getOrElse(GenerationId(r.session, g), fail(at, Refusal.MissingLink))
          // A flat archive pin does not supply the lineage binding used by the shared installation
          // or omission codecs. A held expectation alone is not write authority for either.
          need(!pub.flat || (r.installation.isEmpty && omission.isEmpty), at, Refusal.UnrepresentableStaging)
          val allowed = data.preferences.preference(IndexingService.Chronicle, s.owner).enabled(consent)
          val derived = decision(pub.profile, pub.current, data.accounts.getOrElse(s.owner, fail(at, Refusal.MissingLink)), allowed,
            pub.count, omission)
          need(r.profile.contains(pub.profile) && r.policy == derived, at, Refusal.ManifestMismatch)
          need(r.description.nonEmpty == hasDescription(derived), at, Refusal.ManifestMismatch)
      }
    }
  }

  def current(unit: ReadUnit, id: UUID, at: Key): Option[Current] = located(at) {
    val meter = new Meter(at, MongoTransferArchiveNative.production)
    val s = source(unit, id, meter)
    s.published.map { p =>
      need(!s.tombstone, at, Refusal.ManifestMismatch)
      val flatDocument = p match {
        case PublishedGeneration.Flat(_, _) => Some(point(unit, GenerationDocs.collection, p.generation.toString, meter))
        case _: PublishedGeneration.Lineage => None
      }
      val g = flatDocument.fold(Generations.get(unit, p.generation).getOrElse(fail(at, Refusal.MissingLink)))(GenerationDocs.generation)
      val points = p match {
        case PublishedGeneration.Flat(_, _) => g.flat && g.lineageId.isEmpty
        case PublishedGeneration.Lineage(_, _, lineage, version) => g.lineageId.contains(lineage) && g.version.contains(version)
      }
      need(g.source == id && g.revision == p.revision && g.published && !g.retired && points, at, Refusal.ManifestMismatch)
      val rev = revision(unit, RevisionId(id, g.revision), meter)
      val scope = if (flatDocument.nonEmpty) Published.scope(point(unit, Published.collection, id.toString, meter))
        else Published.get(unit, id).getOrElse(fail(at, Refusal.MissingLink))
      flatDocument.foreach { doc =>
        val described = DescribedRevision(rev.source, rev.revision, rev.request, None)
        val expected = Published.ofFlat(s.owner, doc, described, fail(at, Refusal.ManifestMismatch), PublicationLimits.production)
        need(scope == expected, at, Refusal.ManifestMismatch)
      }
      need(scope.generation == g.id && scope.revision == g.revision && scope.owner == s.owner && scope.profile == g.profile, at, Refusal.ManifestMismatch)
      val d = description(ManifestDescription(project(g.id, g.revision, rev.request.metadata, scope.generated), Set.empty, true, false, None))
      val enabled = Users.get(unit, s.owner).exists(_.enabled)
      if (enabled) need(Targets.get(unit, s.owner).nonEmpty, at, Refusal.MissingLink)
      val pref = MongoAccounts.preference(unit, IndexingService.Chronicle, s.owner)
      val receipt = SearchNative.reading(unit)(MongoPiecesJournal.read(_).latest(chronicle.PiecesPreparationJournal.Key(id, g.id)))
      val omitted = receipt.flatMap(a => a.receipt.collect { case _: chronicle.PiecesPreparationJournal.Receipt.NotIndexed =>
        Omission.valueOf(a.reason.getOrElse(fail(at, Refusal.InvalidRecord)).toString)
      })
      Current(s, g, rev, d, receipt, decision(g.profile, g.current && !g.retired, enabled, pref.enabled(consent), g.pieces.toLong, omitted))
    }
  }
}

private[mongodb] object MongoTransferSearchPiecesPolicy {
  final case class Current(source: StoredSource, generation: StoredGeneration, revision: StoredRevision, desc: Description,
    attempt: Option[chronicle.PiecesPreparationJournal.Attempt], policy: IndexPolicy)
  def generation(session: UUID, id: UUID): Key = Key(Kind.Generation, Vector(Part.Id(session), Part.Id(id)))
  def hasDescription(p: IndexPolicy): Boolean = p match {
    case IndexPolicy.Absent | IndexPolicy.MetadataOnly(_) => false
    case _ => true
  }
  def project(id: UUID, rev: Int, metadata: chronicle.api.Metadata, tags: Iterable[String]): Vector[ProjectionAttribute] =
    SessionProjection.publishedAttributes(SessionProjection.Publication(id, rev, None, metadata, tags.toList)).sorted(using ProjectionAttribute.ordering)
}

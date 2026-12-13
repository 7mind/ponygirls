package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{ArchiveDeclaration, ArchiveProjection, ClaimScope, DomainError, IndexProfileCatalog, PublicationFixtures, SessionProjection, Uploads, Wire}
import chronicle.api.{Chunk, IngestReceipt, IngestRequest, PassageInfo}
import chronicle.storage.files.{FileLayout, ObjectId, RootBinding}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F, TransferPairSupport as Pair}
import ponygirls.mongodb.{ServerSuite, TestDatabase}

import ponygirls.retrieval.{HeldOrdinal, HeldProgress, Incarnation, ManifestDescription, ProjectionAttribute, RestorePiece, StageProgress}
import ponygirls.retrieval.lexical.LexicalRule

/** Checked logical source data exercises the default importer, not PostgreSQL sealing or cutover. */
final class PostgresToMongoStoreImportTest extends ServerSuite {
  import MongoTransferPublicationImportInput.*
  import MongoTransferRegistryImportFixtures.{frames, pages, refused, timed, until}
  import Pair.Wide

  private val owner = config.users.head.id
  private val other = config.users.head.copy(id = "b", login = "b", enabled = true, admin = false)
  private val transferConfig = config.copy(users = config.users :+ other, indexingPolicy = config.indexingPolicy.copy(defaultEnabled = true))
  private val active = transferConfig.copy(users = transferConfig.users.map(_.copy(enabled = true)))
  private val group = F.id(915)
  private val generated = Vector("historical conclusion")
  private val currentRequest = PublicationFixtures.request(List(PublicationFixtures.message("m0", 0, "replacement text")), Some(request.source), 1)
    .copy(metadata = request.metadata.copy(project = Some("new project"), tags = List("new tag")))
  private val revision = RevisionId(session, 2)
  private val job = F.id(916)
  private val file = FileId(ArchiveOrigin.Legacy(revision), 0)

  private def heads(id: RevisionId, owner: String, request: IngestRequest): Vector[Record] = {
    val head = MongoTransferSearchHeadsRows.projection(id.session, id.revision, owner, request,
      ArchiveProjection.latest(request.metadata, Iterator.empty))
    val headIndex = IndexId(SessionProjection.headsNamespace, id.session, IndexSubject.Head(id.revision), id.revision.toString)
    val desc = MongoTransferSearchHeadsRows.description(head)
    val digest = Digest.parse(MongoTransferSearchHeadsRows.progress(head).digest)
    val life = Incarnation.Initial.epoch
    Vector(Record.IndexExpectation(headIndex.namespace, id.session, life, true, Some(owner), None, None, IndexPolicy.Install, Some(headIndex), Some(desc)),
      Record.IndexInstallation(headIndex, life, None, None, Vector(owner), Some(owner), InstallationState.Installed, head.chunks.size,
        digest, desc, None, LexicalRule.id, None)) ++
      head.chunks.zipWithIndex.map((c, n) => MongoTransferSearchHeadsRows.piece(headIndex, n, c, owner))
  }

  private def description(id: GenerationId, revision: Int, request: IngestRequest, tags: Vector[String]): Description = {
    val attrs = SessionProjection.publishedAttributes(SessionProjection.Publication(id.id, revision, None, request.metadata, tags.toList))
      .sorted(using ProjectionAttribute.ordering)
    MongoTransferSearchHeadsRows.description(ManifestDescription(attrs, Set.empty, true, false, None))
  }

  /** A separate versioned pin with its own installed content, so the flat hold cannot create a slot. */
  private def installed: Vector[Record] = {
    val id = RevisionId(F.id(940), 1)
    val gen = GenerationId(id.session, F.id(941))
    val binding = F.id(942)
    val req = PublicationFixtures.request(transcript).copy(files = Nil)
    val profile = MongoTransferRegistryImportFixtures.profile(config)
    val chunk2 = chunk.copy(id = F.id(943), sessionId = id.session)
    val pass2 = passage.copy(id = F.id(944))
    val ref = PieceId(gen.id, 0, chunk2.id)
    val bits = Vector.tabulate(profile.embedding.dimensions)(n => java.lang.Float.floatToRawIntBits(if (n == 1) 1.0f else 0.0f))
    val value = SessionProjection.pieceChunk(chunk2)
    val progress = HeldProgress.append(StageProgress.Empty, RestorePiece(value, HeldOrdinal.Dense,
      Some(bits.map(n => java.lang.Float.intBitsToFloat(n).toDouble).toList)))
    val digest = Digest.parse(progress.digest)
    val index = IndexId(SessionProjection.piecesNamespace, id.session, IndexSubject.Publication(gen.id), s"${gen.id}.${digest.hex}")
    val desc = description(gen, id.revision, req, chunk2.tags.toVector)
    val life = Incarnation.Initial.epoch
    val version = Lineage(gen.id, 0, None, None, None, 1L)
    val end = Position(chronicle.GenerationRows.openMajor, chronicle.GenerationRows.openEnd)
    Vector(Record.Source(id.session, other.id, Uploads.sourceKey(req.source), id.revision, Some(gen.id), false),
      Record.Generation(gen, id.revision, profile.profile, Some(chronicle.api.PassageFormat.ContextAwareProblems.toString), 1L, false, None, Some(version)),
      Record.Passage(gen.id, 0, pass2.id, Value.Opaque(utf8(pass2.summary)), Value.SemanticJson(Wire.encode(PassageInfo.codecJson, pass2)), 1L),
      Record.Span(gen.id, pass2.id, 0L, window), Record.PieceLink(gen.id, chunk2.id, 0, 0),
      Record.Piece(ref, Value.SemanticJson(Wire.encode(Chunk.codecJson, chunk2)), VectorBits.Present(bits.size, bits), None),
      Record.IndexExpectation(index.namespace, id.session, life, true, Some(other.id), Some(gen.id), Some(profile.profile), IndexPolicy.Install, Some(index), Some(desc)),
      Record.IndexInstallation(index, life, Some(chronicle.SearchUnits.profile(profile).id), Some(profile.embedding.id), Vector(other.id), Some(other.id),
        InstallationState.Installed, 1, digest, desc, Some(IndexBinding(id, binding, 6L, 0L, None, None, None, 1, Some(digest), 1)), LexicalRule.id, Some(HeldVectorForm.Float32)),
      MongoTransferSearchPiecesRows.piece(index, 0, ref, other.id, value, HeldOrdinal.Dense, bits)) ++
      SegmentKind.values.map(lane => Record.Interval(gen.id, lane, Some(0), Some(gen.id), Position(0, 0), gen.id, None, end)) ++
      chunk2.tags.flatMap(tag => Vector(Record.PublicationTag(gen.id, tag), Record.LineageTag(gen.id, tag, 1L))) ++
      legacy(id, binding, req) ++ heads(id, other.id, req)
  }

  private def fixture: F.Seed = {
    val base = pointed(generated, blockedSummary = true)
    val profile = MongoTransferRegistryImportFixtures.profile(config).profile
    val life = Incarnation.Initial.epoch
    val piecesDesc = description(GenerationId(session, flat), 1, request, generated)
    val pieces = Record.IndexExpectation(SessionProjection.piecesNamespace, session, life, false, Some(owner), Some(flat), Some(profile),
      IndexPolicy.Held(Hold.OwnerDisabled), None, Some(piecesDesc))
    val directory = Vector(SessionProjection.headsNamespace, SessionProjection.piecesNamespace).flatMap(ns => Vector(
      Record.AdmissionAccount(ns, other.id), Record.AdmissionMember(ns, owner, group.toString)))
    val user = ArchiveDeclaration.of(transferConfig, IndexProfileCatalog.current(transferConfig)).users.find(_.id == other.id).get
    val result = IngestReceipt(currentRequest.requestId, session, revision.revision, job)
    val work = Record.Job(job, revision, profile, F.id(917), JobState.Complete, 0, 0L, None, None, None, 0, None, 0L, 0, None, 0L, Some(F.now), Some(false))
    val receipt = Record.IngestReceipt(owner, Uploads.sourceKey(request.source), currentRequest.requestId, Wire.hash(Wire.canonical(Wire.encode(chronicle.api.IngestRequest.codecJson, currentRequest))),
      Value.SemanticJson(Wire.encode(IngestReceipt.codecJson, result)))
    base.copy(records = base.records.map {
      case r: Record.Source => r.copy(revision = revision.revision)
      case r => r
    } ++ legacy(revision, F.id(918), currentRequest) ++ heads(revision, owner, currentRequest) ++ installed ++ directory ++
      Vector(Record.User(user.id, user.login, user.enabled, user.credential), Record.OwnerTarget(other.id, profile, 6L),
        Record.Group(group, owner, "shared archive"), Record.Member(group, owner), work, receipt, pieces))
  }

  private def open(db: TestDatabase, seed: F.Seed) = MongoTransfer.open(db.endpoint, ServerSuite.Limits,
    MongoTransferProtocolTest.deployment(seed).copy(indexingDefault = transferConfig.indexingPolicy.defaultEnabled), Wide)
  private def storage(db: TestDatabase): MongoStorage =
    new MongoStorage(db.store(), active, IndexProfileCatalog.current(active), Limits.production, UnitSeam.none)
  private def start(db: TestDatabase): MongoStorage = {
    val ordinary = storage(db)
    ordinary.start(ArchiveDeclaration.of(active, IndexProfileCatalog.current(active)), _ => ())
    ordinary
  }

  database.test("the default Store import restores a readable flat pin, then ordinary rebuild retires it") { db =>
    timed("default Store import and rebuild") {
      val seed = fixture
      val generation = seed.records.collectFirst { case g: Record.Generation => g }.get
      F.memory(seed, F.Options()).use { pair =>
        def reopen = open(db, seed)
        for {
          copied <- reopen.use { t => for {
            prepared <- MongoTransferProtocolTest.prepare(pair.source, t, seed)
            (r, seal) = prepared
            rows <- pair.source.exporting(Wide)(v => Kind.values.toVector.traverse(k => pages(v, k).map(k -> _)).map(_.toMap))
            slice = Pair.Slice(pair.source, seal, r, rows)
            p <- Pair.copy(t, slice, Wide)
          } yield (slice, p) }
          (slice, staged) = copied
          r = slice.reservation
          validated <- reopen.use { t =>
            t.journal(r).flatMap { p =>
              assertEquals(p, staged)
              until(t, pair.source, r, Wide, p) { progress => progress.phase match {
                case Phase.Link(raw) => MongoTransferControl.position(raw).promoting
                case _ => false
              }}
            }
          }
          _ <- IO.blocking(assertEquals(db.rows(GenerationDocs.collection.name), Vector.empty))
          partial <- reopen.use { t => until(t, pair.source, r, Wide, validated)(_.phase match {
            case Phase.Link(raw) =>
              val at = MongoTransferControl.position(raw)
              at.promoting && at.more.isEmpty && at.last == MongoTransferStage.id(key(generation))
            case _ => false
          }) }
          _ <- IO.blocking {
            assertEquals(db.rows(GenerationDocs.collection.name).size, 1)
            assertEquals(db.rows(PieceDocs.collection.name), Vector.empty)
            assertEquals(intercept[DomainError](start(db)).code, "transfer-reserved")
          }
          _ <- reopen.use { t => for {
            entry <- t.committed(r, Sequence(partial.sequence.value - 1L)).map(_.get)
            _ <- IO.blocking {
              val bytes = Vector(GenerationDocs.collection, Published.collection).flatMap(c => db.rows(c.name)).map(ContentRows.size).sum
              println(s"flat promotion: $bytes native product BSON bytes; ${entry.evidence}")
            }
            _ <- Pair.fill(t, r, Wide, partial)
          } yield () }
          verified <- reopen.use { t =>
            t.exporting(Pair.Single) { view => for {
              read <- ReadbackWitness.scan(slice.manifest, view, Pair.Single)
              _ <- Kind.values.toVector.traverse_(kind => pages(view, kind).map(rows => assertEquals(frames(rows), frames(slice.rows(kind)))))
              raw <- view.fileWindow(file, 0L, utf8(currentRequest.files.head.content).size)
              _ <- IO(assertEquals(raw, utf8(currentRequest.files.head.content)))
            } yield read }.flatMap(t.verifyAt(r, _))
          }
          retired <- pair.source.retire(r, verified)
          _ <- reopen.use(_.complete(verified, retired, None))
          _ <- reopen.use(_.standing(Some(r.id))).map(s => assert(s.isInstanceOf[TargetStanding.Complete]))
          replacement <- IO.blocking {
            val ordinary = start(db)
            ordinary.reading { unit =>
              val source = Sources.get(unit, session).get
              assertEquals((source.head, source.published), (revision.revision, Some(PublishedGeneration.Flat(flat, 1))))
              val scope = Published.get(unit, session).get
              assertEquals((scope.project, scope.generated, scope.metadata), (request.metadata.project, generated, request.metadata.tags.toVector))
              val viewed = PublicationPorts.forView(unit, session, flat, 1, None)
              val (_, count, chunks) = Generations.chunkPage(unit, viewed, 0, 1, None)
              assertEquals((count, chunks()), (1, List(chunk)))
            }
            val plan = ordinary.reindex.preview(owner)
            ordinary.reindex(owner, F.id(919), plan.targetProfile, plan.selectionHash, confirm = true)
            val claim = ordinary.claim(ordinary.knownProfiles, ClaimScope.Owner(owner), 300).get
            assertEquals((claim.sessionId, claim.revision), (session, revision.revision))
            val outline = Outline.root(session, 1, 1, 1, "replacement")
            assert(ordinary.publishProblems(claim, new OutlinedRows(outline, claim.runId, active.embedding.dimensions,
              active.indexing.metadataHorizonWindows, None, None)))
            ordinary.retire(claim)
            val pin = ordinary.reading(u => Sources.get(u, session).flatMap(_.published)).get
            assertNotEquals(pin.generation, flat)
            pin -> outline
          }
          _ <- IO.blocking {
            val (pin, outline) = replacement
            start(db).reading { unit =>
              val viewed = PublicationPorts.forView(unit, session, pin.generation, pin.revision, None)
              val (_, count, chunks) = Generations.chunkPage(unit, viewed, 0, 1, None)
              assertEquals((count, chunks().map(c => (c.text, c.summary, c.tags))), (1, outline.content.chunks))
              assertEquals(intercept[DomainError](PublicationPorts.forView(unit, session, flat, 1, None)).code, "indexed-view-retired")
            }
          }
        } yield ()
      }.unsafeRunSync()
    }
  }

  database.test("the same archive with Files placement refuses before reservation") { db =>
    timed("default Files refusal") {
      val base = fixture
      val root = RootBinding(FileLayout.Version, base.header.archive, F.id(920), 5L, 6L)
      val placement = Placement.Files(root)
      val objectId = ObjectId(0L, 1L)
      val block = base.records.collectFirst { case b: Record.FileBlock => b }.get
      val seed = base.copy(header = base.header.copy(placement = placement), objects = Map(objectId -> block.bytes),
        records = base.records.filterNot(_.kind == Kind.FileBlock) :+
          Record.FileExtent(block.file, block.offset, objectId, 0L, block.bytes.size.toLong, Digest.hash(block.bytes), root))
      F.memory(seed, F.Options()).use { pair =>
        open(db, seed).use { t => for {
          before <- Pair.pristine(t)
          request = FreezeRequest(FreezeId(seed.header.freeze), before.head.target, placement)
          _ <- pair.roots.exclusively(request) { _ => for {
            frozen <- pair.source.freeze(request)
            _ <- pair.source.exporting(Wide) { view => for {
              manifest <- ExportView.scan(view, Wide)
              _ <- refused(t.preflight(Reservation(frozen, manifest.root), manifest, view), Refusal.Placement)
            } yield () }
          } yield () }
          _ <- open(db, seed).use(Pair.pristine).map(after => assertEquals(after, before))
        } yield () }
      }.unsafeRunSync()
    }
  }
}

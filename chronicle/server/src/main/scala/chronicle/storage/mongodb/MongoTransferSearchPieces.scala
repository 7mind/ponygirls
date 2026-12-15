package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.{IndexProfile, PiecesPreparationJournal as J, SearchPolicy, SearchUnits, SessionProjection, Wire}
import chronicle.storage.transfer.Refusal
import chronicle.storage.transfer.Manifest.{Run as WireRun, *}
import java.nio.ByteBuffer
import java.util.UUID
import scala.math.Ordering.Implicits.infixOrderingOps
import ponygirls.auth.{IndexingPolicy as Consent, IndexingService}
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{ReadUnit, Stored, WriteUnit}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.retrieval.mongodb.{MongoRetrieval, RetrievalLimits}

private[mongodb] final class MongoTransferSearchPieces(deploy: MongoTransfer.Deployment, bounds: Bounds) {
  import MongoTransferKindSeam.*
  import MongoTransferSearchPieces.*
  import MongoTransferSearchHeadsRows.{description, fail, located, need}
  import MongoTransferSearchPiecesRows.*
  import MongoTransferSearchPiecesPolicy.*
  import MongoTransferArchiveNative.{revisionKey, sourceKey}

  val policy = new MongoTransferSearchPiecesPolicy(deploy, bounds)
  private val prefs = MongoAccounts.preferenceDocuments(IndexingService.Chronicle, Consent(deploy.indexingDefault, false, false))
  val retrieval = new MongoRetrieval(namespace, Some(SearchUnits.profile(deploy.profiles.preferred)), SearchPolicy.candidatesPerLeg,
    Some(prefs), RetrievalLimits.production, RetrievalLayout.Manifest)

  def mode(unit: ReadUnit, g: StoredGeneration, at: Key, vectorForm: HeldVectorForm): ManifestMode.Vectors = {
    val profile = Registry.get(unit, g.profile).getOrElse(fail(at, Refusal.MissingLink))
    val store = Registry.spaces.in(unit).get(profile.space).getOrElse(fail(at, Refusal.MissingLink))
    val space = Registry.decodeSpace(store)._2
    val p = IndexProfile(profile.profile, chronicle.IndexPolicy.valueOf(profile.policy), space, profile.descriptor)
    need(deploy.profiles.find(g.profile).forall(_ == p), at, Refusal.ManifestMismatch)
    ManifestMode.Vectors(SearchUnits.profile(p), form(vectorForm))
  }
  private def expectMode(r: Record.IndexInstallation, profile: String, space: String): Unit =
    need(r.profile.contains(profile) && r.space.contains(space), key(r), Refusal.ManifestMismatch)

  def cost(r: Record, input: FrozenRecord): IO[Cost] = IO.defer {
    val at = key(r)
    r match {
      case e: Record.IndexExpectation =>
        admissible(e)
        val life = Incarnation(e.incarnation, e.live)
        policy.frozen(input.source, e).map(_ => if (MongoTransferSearchLives.written(life)) MongoTransferSearchLives.cost(life, at) else NoProduct)
      case i: Record.IndexInstallation => IO {
        admissible(i)
        val p = pairs(i.description, at)
        val metadata = p.iterator.map(a => PairFraming + utf8(a.key.value).size + utf8(a.value.value).size).sum + LeafFraming
        // Switch reserves seven header images. Other units write at most four header images, with
        // one pair page or one fresh piece, charged at its own kind along with its staged singleton.
        val terminal = ContentRows.size(MongoPiecesJournalDocs.document(seeded(i, J.Origin.PublishedFill, i.profile.get, None, None))) + LeafFraming
        Cost(BeginWrites.max(SwitchWrites + 1L), BeginWrites.max(SwitchWrites + MongoPiecesJournalDocs.collection.entries),
          (SwitchWrites * HeaderBytes + terminal).max(BeginWrites * HeaderBytes + metadata), metadata.max(HeaderBytes), continuationBytes = CursorBytes)
      }
      case p: Record.IndexPiece => IO {
        admissible(p)
        val c = chunk(p)
        // Each stored varint takes at most ten bytes, including position deltas in both streams.
        val postings = 10L + LexicalRule.analyze(c.segments).postings.iterator.map(w =>
          utf8(w.term.text).size + 50L + 20L * (w.plain.size.toLong + w.parts.size)).sum
        val payload = postings + LeafFraming + utf8(c.id).size + utf8(c.text).size +
          c.segments.iterator.map(s => utf8(s).size.toLong).sum + vector(p).size * 4L
        need(payload <= PartBytes, at, Refusal.Limit)
        Cost(5L, 5L, 4L * HeaderBytes + payload, payload.max(HeaderBytes))
      }
      case o: Record.IndexOmission => IO {
        val bytes = ContentRows.size(MongoPiecesJournalDocs.document(MongoTransferSearchOmissions.assemble(o, scratch = false)))
        val writes = 2L
        Cost(writes + 1, writes + MongoPiecesJournalDocs.collection.entries, writes * HeaderBytes + bytes, bytes.max(HeaderBytes))
      }
      case _ => IO(fail(at, Refusal.InvalidRecord))
    }
  }.adaptError { case e: ponygirls.storage.StorageFailure if e.failureClass == ponygirls.storage.StorageFailureClass.UnitTooLarge =>
    chronicle.storage.transfer.TransferFailure(Refusal.Limit, Some(r.kind), Some(rangeOf(key(r))))
  }

  private def exact(view: StageView, k: Key, at: Key): Record = view.get(Link.Exact(k)).getOrElse(fail(at, Refusal.MissingLink))
  private def staged(view: StageView, sid: UUID, id: UUID, at: Key): (Record.Source, Record.Generation, Record.Revision) = {
    val s = exact(view, sourceKey(sid), at).asInstanceOf[Record.Source]
    need(!s.tombstone && s.published.contains(id), at, Refusal.MissingLink)
    val g = exact(view, generation(sid, id), at).asInstanceOf[Record.Generation]
    val r = exact(view, revisionKey(Kind.Revision, RevisionId(sid, g.revision)), at).asInstanceOf[Record.Revision]
    (s, g, r)
  }
  private def stagedDescription(view: StageView, g: Record.Generation, r: Record.Revision): Description = {
    val m = Revisions.request(MongoTransferPublicationImportValues.staged(r, view)(ValueField.Envelope)).metadata
    val tags = MongoTransferPublicationImportTags.scopeTags(view, g)
    description(ManifestDescription(project(g.id.id, g.revision, m, tags), Set.empty, true, false, None))
  }
  private def omit(view: StageView, sid: UUID, gid: UUID): Option[Record.IndexOmission] =
    view.next(Kind.IndexOmission, MongoTransferSearchOmissions.keyspace(sid, gid), None).map(_.asInstanceOf[Record.IndexOmission])
  private def pieceAt(view: StageView, id: IndexId, n: Int): Option[Record.IndexPiece] =
    view.next(Kind.IndexPiece, installation(id).parts :+ Part.Num(n), None).map(_.asInstanceOf[Record.IndexPiece])
  /** The job a publication names: of its revision and profile, and either still under the run that made the publication or RENEWED after it (a rebuild,
    * a mass retry, a retry of a completed job or a change of the embedding space gives the row a new run under a later fence, Queued; a worker that then
    * fails it leaves it Failed). A renewed job that had completed would have published its own run and replaced this publication, so it is never Complete.
    * The freeze refuses a job that is Running. */
  private def runBinding(view: StageView, g: Record.Generation, run: Option[WireRun], fence: Option[Long], at: Key): Unit = run.foreach { r =>
    val job = exact(view, Key(Kind.Job, Vector(Part.Id(r.job))), at).asInstanceOf[Record.Job]
    need(g.run.contains(r.run) && job.revision == RevisionId(g.id.session, g.revision) && job.profile == g.profile &&
      (job.run == r.run || (fence.exists(_ < job.fence) && job.state != JobState.Complete)), at, Refusal.MissingLink)
  }
  private def stagedMode(view: StageView, g: Record.Generation, r: Record.IndexInstallation): ManifestMode.Vectors = {
    val at = key(r)
    val p = exact(view, Key(Kind.Profile, Vector(Part.Text(g.profile))), at).asInstanceOf[Record.Profile]
    val space = exact(view, Key(Kind.Space, Vector(Part.Text(p.space))), at).asInstanceOf[Record.Space]
    val json = MongoTransferPublicationImportValues.staged(space, view)(ValueField.Descriptor)
    val m: ManifestMode.Vectors = ManifestMode.Vectors(RetrievalProfile(EmbeddingSpace.verified(space.id, Wire.parse(json)), SessionProjection.retrievalPolicy), form(r.vectorForm.get))
    expectMode(r, m.profile.id, m.profile.space.id)
    m
  }
  private def stagedPiece(view: StageView, p: Record.IndexPiece, i: Record.IndexInstallation): Unit = {
    val at = key(p); val id = p.installation; val ref = p.piece.get
    val (s, g, _) = staged(view, id.session, candidate(id, at), at)
    need(p.slot < i.pieceCount && p.postings.owner == s.owner && pieceAt(view, id, p.slot).contains(p), at, Refusal.InvalidDensity)
    val membership = g.lineage.toVector.flatMap { l =>
      view.group(Kind.Interval, Vector(Part.Id(l.id), Part.Num(SegmentKind.Piece.ordinal))).collect { case x: Record.Interval if
        x.since.exists(_ <= l.version) && x.until.forall(_ > l.version) && x.lo <= Position(0, p.slot.toLong) && x.hi > Position(0, p.slot.toLong) => x.origin }
    }
    need(membership == Vector(ref.origin) && ref.ordinal == p.slot, at, Refusal.InvalidDensity)
    val archived = view.get(Link.PieceId(ref.origin, ref.id)).collect { case a: Record.Piece if a.id == ref => a }.getOrElse(fail(at, Refusal.MissingLink))
    val body = MongoTransferPublicationImportValues.staged(archived, view)(ValueField.Payload)
    val c = Wire.decode(chronicle.api.Chunk.codecJson, Wire.parse(body))
    need(c.sessionId == id.session && SessionProjection.pieceChunk(c) == chunk(p), at, Refusal.ManifestMismatch)
  }

  def validate(view: StageView, row: Record, more: Option[Bytes]): Option[Bytes] = located(key(row)) {
    val at = key(row)
    row match {
      case r: Record.IndexExpectation =>
        need(more.isEmpty, at, Refusal.InvalidCursor)
        r.publication.foreach { g =>
          val (_, gen, rev) = staged(view, r.session, g, at)
          need(r.description.forall(_ == stagedDescription(view, gen, rev)), at, Refusal.ManifestMismatch)
          val terminal = omit(view, r.session, g)
          terminal.foreach(o => need(o.receipt.remaining == IndexLife(r.incarnation, r.live) && r.installation.isEmpty, at, Refusal.ManifestMismatch))
          r.installation.foreach(i => exact(view, installation(i), at))
        }
        None
      case i: Record.IndexInstallation =>
        val (s, g, r) = staged(view, i.id.session, candidate(i.id, at), at)
        val b = i.binding.get
        val expect = exact(view, expectation(s.session), at).asInstanceOf[Record.IndexExpectation]
        val held = expect.policy.isInstanceOf[IndexPolicy.Held]
        need(expect.installation.contains(i.id) && expect.live && expect.incarnation == i.incarnation && expect.description.contains(i.description) &&
          i.admissionOwner.contains(s.owner) && i.state == (if (held) InstallationState.Held else InstallationState.Installed) &&
          b.revision == r.id && b.revisionBinding == r.binding && g.lineage.exists(_.pieces == i.pieceCount), at, Refusal.ManifestMismatch)
        runBinding(view, g, b.resumed, b.fence, at)
        val m = stagedMode(view, g, i)
        val previous = more.fold(StageProgress.Empty)(readProgress(_, at))
        need(previous.next >= 0 && previous.next <= i.pieceCount, at, Refusal.InvalidCursor)
        if (previous.next == i.pieceCount) {
          need(previous.digest == i.projectionDigest.hex, at, Refusal.ManifestMismatch)
          None
        } else {
          val p = pieceAt(view, i.id, previous.next).getOrElse(fail(Key(Kind.IndexPiece, at.parts :+ Part.Num(previous.next)), Refusal.InvalidDensity))
          Some(writeProgress(HeldProgress.append(previous, restorePiece(p, m))))
        }
      case p: Record.IndexPiece =>
        need(more.isEmpty, at, Refusal.InvalidCursor)
        stagedPiece(view, p, exact(view, installation(p.installation), at).asInstanceOf[Record.IndexInstallation]); None
      case o: Record.IndexOmission =>
        need(more.isEmpty, at, Refusal.InvalidCursor)
        val (s, g, r) = staged(view, o.session, o.candidate, at)
        val b = o.binding
        val e = exact(view, expectation(o.session), at).asInstanceOf[Record.IndexExpectation]
        need(omit(view, o.session, o.candidate).contains(o) && e.installation.isEmpty && e.incarnation == o.receipt.remaining.epoch &&
          e.live == o.receipt.remaining.live && b.owner == s.owner && b.revision == r.id && b.revisionBinding == r.binding &&
          b.profile == g.profile && g.lineage.exists(_.pieces == b.pieceCount), at, Refusal.ManifestMismatch)
        MongoTransferSearchOmissions.assemble(o, scratch = false).binding.origin match {
          case J.Origin.PublishedFill => need(b.previousPublication.contains(g.id.id), at, Refusal.ManifestMismatch)
          case J.Origin.Claimed(job, run, fence, _) => runBinding(view, g, Some(WireRun(job, run)), Some(fence), at)
        }
        val pins = b.indexed.toVector.flatMap(i => i.expected.toVector ++ i.carryParent) ++ o.receipt.detached.toVector.flatMap(_.pin)
        pins.foreach(p => need(p.publication == MongoTransferSearchOmissions.publication(p.version).filter(i =>
          view.get(Link.Exact(generation(o.session, i))).nonEmpty), at, Refusal.MissingLink))
        None
      case _ => fail(at, Refusal.InvalidRecord)
    }
  }

  def requireExpected(view: StageView, s: Record.Source): Unit = if (!s.tombstone && s.published.nonEmpty) {
    val at = expectation(s.session)
    need(view.get(Link.Exact(at)).nonEmpty, at, Refusal.MissingLink)
  }
  def promote(unit: WriteUnit, view: StageView, row: Record, more: Option[Bytes]): Promotion = located(key(row)) {
    val at = key(row)
    row match {
      case e: Record.IndexExpectation =>
        need(more.isEmpty, at, Refusal.InvalidCursor)
        // The only place a life is written: installations and omissions find it established.
        val life = Incarnation(e.incarnation, e.live)
        if (MongoTransferSearchLives.written(life)) MongoTransferSearchLives.establish(unit, retrieval, e.session, life, at)
        Promotion(None, Vector.empty)
      case i: Record.IndexInstallation => MongoRetrieval.joint(unit, Vector(retrieval), Map(namespace -> 1)) { handles =>
        val index = handles.head
        val id = i.id; val sid = id.session.toString
        val context = policy.current(unit, id.session, at).getOrElse(fail(at, Refusal.MissingLink))
        val m = mode(unit, context.generation, at, i.vectorForm.get)
        expectMode(i, m.profile.id, m.profile.space.id)
        val b = i.binding.get
        val g = context.generation
        need(i.description == context.desc && context.source.owner == i.owners.head && g.id == candidate(i.id, at) &&
          g.pieces == i.pieceCount && b.revision.revision == g.revision && b.revisionBinding == context.revision.binding, at, Refusal.ManifestMismatch)
        val current = Incarnation(i.incarnation, true)
        val origin = b.resumed.fold[J.Origin](J.Origin.PublishedFill)(r => J.Origin.Claimed(r.job, r.run, b.fence.get, g.id.toString))
        val a = seeded(i, origin, g.profile, g.parent, None)
        val spec = RestoreSpec(StageSpec(sid, current, id.version, None, ManifestAuthority(view.binding.hex, None), LexicalRule.id,
          m, i.pieceCount, DescriptionToken(namespace, sid, current, a.request), i.owners.toSet, i.admissionOwner, None,
          i.projectionDigest.hex, None), HeldPublication(namespace, sid, current, ManifestPin(id.version, id.version), i.owners.toSet,
          i.admissionOwner, LexicalRule.id, m, i.pieceCount, i.projectionDigest.hex), view.binding.hex)
        def auth = Some(spec.target.authority)
        val proof: HeldProof = access => access == HeldAccess.Import(spec) && view.get(Link.Exact(at)).contains(i)
        val pos = more.map(readCursor(_, at))
        val progress = pos match {
          case None =>
            need(index.manifestHead(sid).isEmpty && index.incarnation(sid) == current, at, Refusal.TargetChanged)
            val t = index.beginDescription(DescriptionSpec(sid, current, DescriptionTarget.Install(id.version, None, spec.target.owners),
              a.request, Header, i.description.pairCount))
            val ps = pairs(i.description, at)
            if (ps.nonEmpty) index.appendDescription(t, 0, ps)
            val stage = index.beginRestore(spec)(auth, proof)
            Some(writeCursor(stage.stage.id, 0, 0))
          case Some((native, appended, previousSeal)) =>
            val t = RestoreToken(StageToken(namespace, sid, current, id.version, native))
            val status = index.stageStatus(t.stage)
            val checked = status.verification.fold(0)(_.checked)
            need(status.appended.next == appended && checked == previousSeal, at, Refusal.InvalidCursor)
            val expected = StageProgress(i.pieceCount, i.projectionDigest.hex)
            if (status.appended.next < i.pieceCount) {
              val p = pieceAt(view, i.id, status.appended.next).getOrElse(fail(at, Refusal.MissingLink))
              val offered = restorePiece(p, m)
              val end = index.restorePart(t, RestorePart.Chunks(p.slot, Vector(offered)))(auth, proof)
              need(end == HeldProgress.append(status.appended, offered), at, Refusal.ManifestMismatch)
              Some(writeCursor(native, end.next, 0))
            } else if (!status.verification.exists(_.sealedVersion)) {
              val step = index.sealRestore(t, expected, checked)(auth, proof)
              Some(writeCursor(native, appended, step.checked))
            } else {
              val pin = index.restore(t)(auth, proof)
              val result = a.copy(description = Some(spec.target.description), stage = Some(t.stage), checked = checked,
                receipt = Some(J.Receipt.Installed(pin)))
              MongoPiecesJournal.adopt(unit, result, index)
              None
            }
        }
        Promotion(progress, Vector.empty)
      }
      case o: Record.IndexOmission =>
        need(more.isEmpty, at, Refusal.InvalidCursor)
        MongoRetrieval.joint(unit, Vector(retrieval), Map(namespace -> 0)) { handles =>
          MongoTransferSearchOmissions.promote(unit, handles.head, o)
        }
        Promotion(None, Vector.empty)
      case _: Record.IndexPiece => need(more.isEmpty, at, Refusal.InvalidCursor); Promotion(None, Vector.empty)
      case _ => fail(at, Refusal.InvalidRecord)
    }
  }
}

private[mongodb] object MongoTransferSearchPieces {
  import MongoTransferSearchPiecesRows.*
  import MongoTransferSearchHeadsRows.{fail, need}
  val collections = Vector(MongoPiecesJournalDocs.collection)
  private val Header = ManifestDescription(Vector.empty, Set.empty, true, false, None)
  private val HeaderBytes = BlockBytes / 4L
  private val SwitchWrites = 7L
  private val BeginWrites = 11L
  private val LeafFraming = 1024L
  private val PairFraming = 128L
  private val PartBytes = 2 * BlockBytes
  private val UuidBytes = 36
  private val ProgressBytes = 64 + Integer.BYTES
  private val TargetCursorBytes = UuidBytes + 2 * Integer.BYTES
  private val CursorBytes = ProgressBytes.max(TargetCursorBytes)
  private def writeProgress(p: StageProgress): Bytes = ByteBuffer.allocate(ProgressBytes).putInt(p.next).put(utf8(p.digest).toArray).array().toVector
  private def readProgress(raw: Bytes, at: Key): StageProgress = {
    need(raw.size == ProgressBytes, at, Refusal.InvalidCursor)
    val b = ByteBuffer.wrap(raw.toArray)
    StageProgress(b.getInt, new String(raw.drop(Integer.BYTES).toArray, java.nio.charset.StandardCharsets.UTF_8))
  }
  private def writeCursor(id: String, appended: Int, checked: Int): Bytes =
    ByteBuffer.allocate(TargetCursorBytes).putInt(appended).putInt(checked).put(utf8(id).toArray).array().toVector
  private def readCursor(raw: Bytes, at: Key): (String, Int, Int) = {
    need(raw.size == TargetCursorBytes, at, Refusal.InvalidCursor)
    val id = new String(raw.drop(2 * Integer.BYTES).toArray, java.nio.charset.StandardCharsets.UTF_8)
    need(UUID.fromString(id).toString == id, at, Refusal.InvalidCursor)
    val b = ByteBuffer.wrap(raw.toArray)
    (id, b.getInt, b.getInt)
  }
  def pairDigest(pairs: Vector[ProjectionAttribute]): String = {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    pairs.foreach { pair =>
      Vector(pair.key.value, pair.value.value).foreach { text =>
        val bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8)
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array())
        digest.update(bytes)
      }
    }
    java.util.HexFormat.of().formatHex(digest.digest())
  }
  /** The attempt a native preparation of the installation would have left. Its binding names the GENERATION's profile (the name
    * of the publication, which the shared search door compares with its generation's), not the retrieval profile that the
    * installation's manifest carries. */
  private def seeded(r: Record.IndexInstallation, origin: J.Origin, profile: String, prior: Option[UUID], token: Option[StageToken]): J.Attempt = {
    val b = r.binding.get
    // A native attempt of origin published fill names THIS publication as its pointer; a claimed one names its parent publication.
    val pointer = if (origin == J.Origin.PublishedFill) Some(candidate(r.id, key(r))) else prior
    val i = J.Indexed(Incarnation(r.incarnation, true), None, form(r.vectorForm.get), r.projectionDigest.hex, r.description.pairCount,
      pairDigest(pairs(r.description, key(r))), None)
    val j = J.Binding(origin, r.owners.head, b.targetEpoch, b.indexingEpoch, profile, b.revision.revision, b.revisionBinding, pointer, r.pieceCount, Some(i))
    J.pending(J.Key(r.id.session, candidate(r.id, key(r))), 1, j).copy(state = J.State.Sealed, stage = token,
      pairs = r.description.pairCount, appended = StageProgress(r.pieceCount, r.projectionDigest.hex))
  }
}

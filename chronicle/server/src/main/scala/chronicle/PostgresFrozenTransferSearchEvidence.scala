package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferSearchNative.*
import PostgresFrozenTransferSearchAttributes as Attributes
import PostgresTransferBlockSeam.{Coordinate, Entry, Grid, Locator, PreparedField, Window}
import PostgresTransferOrderSeam.Identity
import io.circe.Json
import java.sql.ResultSet
import java.util.UUID
import ponygirls.retrieval.{ChunkProvenance, HeldOrdinal, Incarnation, InputChunk, ManifestMode, ManifestVectorForm, RetrievalUnit, SourceProjection}
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.retrieval.postgres.ManifestTransferSearch as Library

private[chronicle] final class PostgresFrozenTransferSearchEvidence(catalog: IndexProfileCatalog, defaultIndexing: Boolean) {
  import PostgresFrozenTransferSearchEvidence.*

  private val activeProfile = SearchUnits.profile(catalog.preferred)
  private def uuid(r: ResultSet,col: String): UUID = r.getObject(col,classOf[UUID])
  private def life(r: ResultSet, epoch: String, live: String): IndexLife = IndexLife(r.getLong(epoch),r.getBoolean(live))
  private def long(r: ResultSet, col: String): Option[Long] = Option(r.getObject(col,classOf[java.lang.Long])).map(_.longValue())
  private def where(w: Read): String = s"FROM ONLY ${w.s.table(Attempts)}"
  private val projections = Vector("owner","profile","expected_version","expected_pin","expected_metadata","vector_form","version",
    "content_digest","pair_digest","stage_token","state","reason","appended_digest","carry_parent_pin","binding_kind","installed_pin","detached_version","detached_pin")
  private def attemptSize(w: Read): String = projections.map(w.len).mkString("(","+",")*12")
  private def attempt(w: Read,r: ResultSet,session: UUID,candidate: UUID): Attempt = {
    val origin = r.getString("binding_kind") match {
      case "claimed" => PreparationOrigin.Claimed(Run(uuid(r,"job_id"),uuid(r,"run_id")),r.getLong("fence"))
      case "published-fill" => PreparationOrigin.PublishedFill
      case _ => throw TransferFailure(Refusal.InvalidRecord,Some(w.kind))
    }
    val ref = RevisionId(session,r.getInt("revision"))
    val previousPublication = Option(uuid(r,"legacy_head"))
    val content = Option(r.getString("content_digest")).map(Digest.parse)
    val old = Option(r.getString("expected_version")).map(v => pin(w,session,v))
    val indexed = long(r,"incarnation").map { epoch =>
      val current = w.need(Option(r.getString("version")),Refusal.InvalidRecord)
      val digest = w.need(content,Refusal.InvalidRecord)
      w.check(current == s"$candidate.${digest.hex}")
      val carry = Option(r.getString("carry_parent_pin")).map(p => {
        w.check(Option(r.getString("expected_pin")).contains(p))
        w.need(old,Refusal.InvalidRecord)
      })
      OmissionIndex(IndexLife(epoch,true),old,form(ManifestVectorForm.valueOf(r.getString("vector_form"))),current,digest,
        r.getInt("pair_count"),Digest.parse(r.getString("pair_digest")),carry)
    }
    val binding = OmissionBinding(origin,r.getString("owner"),ref,uuid(r,"revision_binding"),r.getString("profile"),r.getLong("target_epoch"),
      r.getLong("indexing_epoch"),previousPublication,r.getInt("piece_count"),indexed)
    val receipt = long(r,"remaining_epoch").map { _ =>
      val detached = long(r,"detached_epoch").map(e => Detached(IndexLife(e,true),Option(r.getString("detached_version")).map(v => pin(w,session,v))))
      OmissionReceipt(detached,life(r,"remaining_epoch","remaining_live"))
    }
    val reason = Option(r.getString("reason")).map(r => Omission.values.find(_.toString.equalsIgnoreCase(r)).get)
    Attempt(r.getInt("attempt"),r.getString("state"),binding,reason,receipt,Option(r.getString("stage_token")),
      Option(r.getString("installed_pin")),r.getInt("appended"),Digest.parse(r.getString("appended_digest")),r.getInt("checked"))
  }
  private val attemptColumns = projections.mkString(",") + ",attempt,job_id,run_id,fence,revision,revision_binding,legacy_head,incarnation,pair_count,target_epoch,indexing_epoch,piece_count,remaining_epoch,remaining_live,detached_epoch,appended,checked"
  private def attemptPlans(w: Read,session: UUID,candidate: UUID): (PostgresFrozenTransferRead.Query,PostgresFrozenTransferRead.Query) = {
    import PostgresFrozenTransferRead.Query
    w.orders(Attempts -> Vector("session_id","candidate","attempt"))
    val tail = s"${where(w)} WHERE session_id=? AND candidate=? ORDER BY attempt DESC LIMIT 1"
    val args = List(session,candidate)
    (Query(s"SELECT 256+${attemptSize(w)} $tail",args),Query(s"SELECT $attemptColumns $tail",args))
  }
  def latestPlan(w: Read,session: UUID,candidate: UUID): PostgresFrozenTransferRead.Query = attemptPlans(w,session,candidate)._2
  def latest(w: Read,session: UUID,candidate: UUID): Option[Attempt] = {
    val (size,query) = attemptPlans(w,session,candidate)
    w.rows(size.sql,size.args,1)(_.getLong(1)).headOption.flatMap { bytes =>
      w.budget.allocate(bytes)
      val result = w.rows(query.sql,query.args,1)(attempt(w,_,session,candidate)).headOption
      w.check(result.nonEmpty,Refusal.SourceChanged)
      result
    }
  }
  /** Visible nonterminal rows are open preparations, whose product writer caps them per candidate.
    * Receipt-bearing rows are terminal; abandoned rows never consume this partial index's suffix. */
  private def decision(w: Read,session: UUID,candidate: UUID): Option[Omission] = {
    w.orders(Attempts -> Vector("session_id","candidate","attempt"))
    w.nativeIndex(Attempts,"ch_pieces_preparation_visible",Vector("session_id","candidate","attempt"),Some("(state <> 'abandoned'::text)"))
    val n = PiecesPreparationJournal.AttemptsPerCandidate+1
    val found = w.sized(s"${where(w)} WHERE session_id=? AND candidate=? AND state<>'abandoned' ORDER BY attempt DESC LIMIT ?",
      List(session,candidate,n),n,s"(${w.len("state")}+${w.len("reason")})*8","state,reason")(r => (r.getString(1),Option(r.getString(2))))
    val terminal = found.find((state,_) => state == "not-indexable" || state == "sealed")
    w.check(terminal.nonEmpty || found.size < n,Refusal.ManifestMismatch)
    terminal.collect { case ("not-indexable", reason) => w.need(reason.flatMap(r => Omission.values.find(_.toString.equalsIgnoreCase(r))),Refusal.InvalidRecord) }
  }
  def attemptKeys(w: Read,after: Option[(UUID,UUID,Int)],limit: Int): Vector[(UUID,UUID,Int)] = {
    val where = after.fold("")(_ => "WHERE (session_id,candidate,attempt)>(?,?,?)")
    w.rows(s"SELECT session_id,candidate,attempt ${this.where(w)} $where ORDER BY session_id,candidate,attempt LIMIT ?",
      after.toVector.flatMap((s,c,i) => Vector[Sql.Param](s,c,i)) :+ limit,limit)(r => (uuid(r,"session_id"),uuid(r,"candidate"),r.getInt(3)))
  }
  private def installationAttempt(w: Read,i: Installed,g: Generation): Attempt = {
    val id = i.id
    val head = i.head
    w.nativeIndex(Attempts,"ch_pieces_preparation_replacement",Vector("session_id","candidate","binding_kind","version","incarnation","attempt"),
      Some("(stage_token IS NOT NULL)"),descendingLast=true)
    val seek = s"""${where(w)} WHERE session_id=? AND candidate=? AND binding_kind=? AND version=?
      AND incarnation=? AND stage_token IS NOT NULL ORDER BY attempt DESC LIMIT 1"""
    val found = Vector("claimed","published-fill").flatMap { mode =>
      w.sized(seek,List(id.session,g.id,mode,head.pin.version,head.incarnation.epoch),1,attemptSize(w),attemptColumns)(attempt(w,_,id.session,g.id))
    }.filter(a => a.stage.contains(head.pin.id) && a.installed.contains(head.pin.id))
    if (found.isEmpty && hasRestoreReceipt(w,i,g))
      throw TransferFailure(Refusal.UnrepresentableStaging,Some(w.kind),Some(rangeOf(indexKey(w.kind,id))))
    w.check(found.size == 1,Refusal.MissingLink)
    found.head
  }

  /** The partial anchor addresses the exact installed version, not the latest attempt for this session.
    * Only an install receipt can classify the already-checked native head as an unsupported restore. */
  private def hasRestoreReceipt(w: Read,i: Installed,g: Generation): Boolean = {
    val h = i.head
    val table = w.s.table(RestoreJournal)
    w.nativeIndex(RestoreJournal,"ch_held_restore_anchor",Vector("session_id","epoch","version"),Some("(stage_id IS NOT NULL)"))
    w.physicalOrder()
    val point: Vector[Sql.Param] = Vector(i.id.session,h.incarnation.epoch,h.pin.version)
    val seek = restoreAnchor(table)
    def probe[A](select: String,extra: Vector[Sql.Param])(decode: ResultSet => A): Option[A] = {
      val anchors = w.rows(s"$seek $select FROM anchor",point ++ point ++ extra,RestoreAnchorRows)(decode)
      w.check(anchors.size <= 1,Refusal.SourceLayout)
      anchors.headOption
    }
    val spec = i.stage.spec
    val attempt = Option.when(spec.authority.claim.isEmpty && spec.authority.build.startsWith(RestoreAuthorityPrefix)) {
      spec.authority.build.stripPrefix(RestoreAuthorityPrefix)
    }.flatMap(raw => scala.util.Try(UUID.fromString(raw)).toOption.filter(_.toString == raw))
    val size = probe(RestoreSizing,Vector(h.pin.version,h.pin.id))(r => (r.getBoolean(1),r.getLong(2),Option(r.getString(3))))
    size.exists { (matches,stored,compression) => matches && attempt.exists { expectedAttempt =>
      w.check(stored > 0 && stored <= PostgresTransferDatumRenderer.NativeCap,Refusal.Limit)
      val withHeader = stored + java.lang.Integer.BYTES
      // Neither size field detoasts. Admit the codec's worst case before any extraction, even the first JSON path.
      val upper = compression match {
        case None => withHeader
        case Some("lz4" | "pglz") => withHeader * RestoreToastExpansion
        case _ => throw TransferFailure(Refusal.Limit,Some(w.kind))
      }
      w.check(upper <= PostgresTransferDatumRenderer.NativeCap,Refusal.Limit)
      w.budget.allocate(stored + upper * RestoreWitnessCopies)
      i.stage.mode match {
        case held: ManifestMode.Vectors =>
          // Compact positional fields of PostgresHeldRestoreJournal's codec. A refresh moves the head's
          // metadata root, not the original installation root written into the receipt by the switch.
          def str(s: String): Json = Json.fromString(s)
          def num(n: Long): Json = Json.fromLong(n)
          val session = str(i.id.session.toString)
          val version = str(h.pin.version)
          val token = str(h.pin.id)
          val life = Json.arr(num(h.incarnation.epoch),Json.fromBoolean(h.incarnation.live))
          val source = Json.arr(session,str(w.revisionBinding(RevisionId(i.id.session,1)).toString),str(i.source.owner),
            str(g.id.toString),num(g.revision),str(w.revisionBinding(RevisionId(i.id.session,g.revision)).toString),
            g.lineage.fold(Json.Null)((id,v) => Json.arr(str(id.toString),num(v))))
          val expected = Json.obj(
            "source" -> source,
            "phase" -> str(HeldRestoreJournal.Phase.Sealed.toString),
            "stage" -> Json.arr(str(i.id.namespace),session,life,version,token),
            "target" -> Json.arr(session,version,str(spec.authority.build),spec.authority.claim.fold(Json.Null)(str),
              str(spec.description.namespace),str(spec.description.request)),
            "receipt" -> Json.arr(life,Json.arr(version,token,str(i.stage.root))),
            "rule" -> Json.arr(str(spec.rule.name),num(spec.rule.revision),str(spec.rule.specSha256)),
            "form" -> str(held.form.toString),
            "count" -> num(h.count),
            "content" -> str(h.digest),
            "appended" -> Json.arr(num(i.stage.appended.next),str(i.stage.appended.digest)),
            "verification" -> Json.arr(num(i.stage.checked.next),Json.fromBoolean(i.stage.sealedVersion)))
          val receipt = w.need(probe("""SELECT (attempt=? AND checkpoint->'attempt'=pg_catalog.to_jsonb(attempt)
              AND pg_catalog.jsonb_typeof(checkpoint->'profile')='array'
              AND checkpoint#>'{fence,5}'=?::jsonb
              AND NOT EXISTS (SELECT 1 FROM pg_catalog.jsonb_each(?::jsonb) AS expected(key,value)
                WHERE checkpoint->expected.key IS DISTINCT FROM expected.value)) IS TRUE""",
            Vector(expectedAttempt,life.noSpaces,expected.noSpaces))(_.getBoolean(1)),Refusal.SourceChanged)
          receipt && verifiedRestoreProfile(w,PostgresFrozenTransferRead.Query(
            s"$seek SELECT checkpoint->'profile' FROM anchor",point ++ point),g,held)
        case _ => false
      }
    }}
  }
  private def verifiedRestoreProfile(w: Read,datum: PostgresFrozenTransferRead.Query,g: Generation,held: ManifestMode.Vectors): Boolean = {
    // The parent JSONB was charged before extraction. Only the bounded profile field crosses JDBC,
    // with the renderer's own text/depth checks. Verify the descriptor hashes as the held writer does.
    w.budget.visit(RestoreAnchorRows * RestoreProfileReads)
    val profile = PostgresTransferDatumRenderer.admit(w.s,w.kind,datum)
    val n = profile.nativeCharge
    w.budget.allocate(n.storedBytes + n.expandedBytes * 24 + n.textBytes * 8)
    profile.prove().json.asArray.exists {
      case Vector(name,policy,space,embedding,annotation) if name.asString.contains(g.profile) && space.asString.contains(held.profile.space.id) =>
        policy.asString.exists { p =>
          try SearchUnits.profile(HeldPiecesWork.profile(g.profile,held.profile.space.id,embedding,p,annotation)) == held.profile
          catch { case _: HeldPiecesWork.Invalid => false }
        }
      case _ => false
    }
  }
  private def pin(w: Read,session: UUID,version: String): LogicalPin = {
    val id = version.split("\\.",-1) match {
      case Array(raw,digest) if digest.matches("[0-9a-f]{64}") =>
        val valid = scala.util.Try(UUID.fromString(raw)).toOption.filter(_.toString == raw)
        valid.filter(id => w.generation(id).exists(_.session == session))
      case _ => None
    }
    // As soon as the old root is collectable it is not evidence; whether collection
    // happened must not change this receipt. The version survives even without a row.
    LogicalPin(version,id,None)
  }
  private def logicalId(w: Read,ns: String,head: Library.Head): IndexId = if (ns == heads) {
    val rev = w.need(head.pin.version.toIntOption.filter(r => r > 0 && r.toString == head.pin.version),Refusal.InvalidRecord)
    IndexId(ns,head.source,IndexSubject.Head(rev),head.pin.version)
  } else {
    w.check(ns == pieces,Refusal.InvalidRecord)
    val id = w.need(pin(w,head.source,head.pin.version).publication)
    IndexId(ns,head.source,IndexSubject.Publication(id),head.pin.version)
  }
  private def currentGeneration(w: Read,source: Source): Option[Generation] = source.published.map { id =>
    val g = w.need(w.generation(id))
    w.check(g.session == source.id && !source.tombstone,Refusal.MissingLink)
    g
  }
  private def policy(w: Read,source: Source,g: Generation): IndexPolicy = {
    if (!PiecesPreparation.matchesSpace(catalog,activeProfile,g.profile)) IndexPolicy.Held(Hold.EmbeddingSpace)
    else if (g.retired || !g.currentFormat) IndexPolicy.Held(Hold.StoredForm)
    else if (w.target(source.owner).isEmpty) IndexPolicy.Held(Hold.OwnerDisabled)
    else if (!w.allows(source.owner,defaultIndexing)) IndexPolicy.Held(Hold.IndexingDisabled)
    else decision(w,source.id,g.id) match {
      case Some(reason) => IndexPolicy.MetadataOnly(reason)
      case None => w.fillCount(g) match {
        case None => IndexPolicy.Held(Hold.StoredForm)
        case Some(n) if n > RetrievalUnit.MaxManifestPieces => IndexPolicy.MetadataOnly(Omission.Count)
        case _ => IndexPolicy.Install
      }
    }
  }
  def expectation(w: Read, ns: String, source: Source, current: Option[Library.Head]): Option[(Record.IndexExpectation, Option[Attributes.Proof])] = {
    w.orders(Library.Heads -> Vector("namespace","source_id"),Library.Lives -> Vector("namespace","source_id"))
    val actual = w.lib.life(ns,source.id)
    val installation = current.map(h => logicalId(w,ns,h))
    if (ns == heads && !source.tombstone && w.revisionExists(source)) {
      val p = w.headProjection(source)
      val i = Identity.Expectation(ns,source.id)
      val k = Key(Kind.IndexExpectation,Vector(Part.Text(ns),Part.Id(source.id)))
      val proof = Attributes.metadataHead(w,k,locator(k),p,Some(i))
      val row: Record.IndexExpectation = Record.IndexExpectation(ns,source.id,actual.epoch,actual.live,Some(source.owner),None,None,IndexPolicy.Install,installation,
        Some(Description(p.eligible,p.archived,p.expiresAt.map(_.value),p.audience.toVector,proof.count,proof.value,proof.digest)))
      Some((row,Some(proof)))
    } else if (ns == pieces && !source.tombstone && source.published.nonEmpty) {
      val g = currentGeneration(w,source).get
      val decision = policy(w,source,g)
      val desc = decision match {
        case IndexPolicy.MetadataOnly(_) => None
        case _ =>
          val k = Key(Kind.IndexExpectation,Vector(Part.Text(ns),Part.Id(source.id)))
          Some(Attributes.published(w,k,locator(k),g,Identity.Expectation(ns,source.id)))
      }
      val row: Record.IndexExpectation = Record.IndexExpectation(ns,source.id,actual.epoch,actual.live,Some(source.owner),Some(g.id),Some(g.profile),decision,installation,
        desc.map(p => Description(true,false,None,Vector.empty,p.count,p.value,p.digest)))
      Some((row,desc))
    } else Option.when(actual != Incarnation.Initial || installation.nonEmpty) {
      w.check(installation.isEmpty,Refusal.MissingLink)
      Record.IndexExpectation(ns,source.id,actual.epoch,actual.live,Some(source.owner),None,None,IndexPolicy.Absent,None,None) -> None
    }
  }

  def atHead(w: Read,ns: String,h: Library.Head): Installed = {
    w.orders(Library.Stages -> Vector("namespace","token"),Library.Lives -> Vector("namespace","source_id"),
      Library.Versions -> Vector("namespace","source_id","epoch","version_key"),Library.Rules -> Vector("namespace"))
    val id = logicalId(w,ns,h)
    val source = w.need(w.source(id.session))
    val stage = w.need(w.lib.stage(ns,h.pin.id))
    val rule = w.lib.rule(ns)
    w.check(!source.tombstone && stage.spec.rule == rule && stage.spec.owners == Set(source.owner) &&
      stage.spec.admissionOwner.contains(source.owner) && w.lib.installed(ns,h,stage),Refusal.ManifestMismatch)
    val g = id.subject match {
      case IndexSubject.Head(r) =>
        w.check(r == source.revision && stage.mode == ManifestMode.WordsOnly && h.count > 0,Refusal.ManifestMismatch)
        None
      case IndexSubject.Publication(id) =>
        val g = w.need(currentGeneration(w,source))
        w.check(g.id == id,Refusal.ManifestMismatch)
        Some(g)
    }
    Installed(id,source,g,h,stage)
  }

  def installation(w: Read,i: Installed): (Record.IndexInstallation, Option[PreparedField]) = {
    val k = indexKey(Kind.IndexInstallation,i.id)
    val d = description(w,i)
    val headProjection = Option.when(i.g.isEmpty)(w.headProjection(i.source))
    val attempt = i.g.map(g => installationAttempt(w,i,g))
    val original = i.head.root == i.stage.root
    val prepared = Option.when(original)(attempt.flatMap(_.binding.indexed).map(x => x.pairCount -> x.pairDigest)).flatten
    val refreshed = i.g.filterNot(_ => original)
    val proof = Attributes.installed(w,k,locator(k),d,headProjection,prepared,refreshed)
    val desc = Description(d.eligible,d.archived,d.expiry,d.audience,d.count,proof.value,proof.digest)
    val (state,profile,space,binding,vector) = i.g match {
      case Some(g) =>
        val a = w.need(attempt,Refusal.MissingLink)
        val b = a.binding
        val v = w.need(b.indexed,Refusal.InvalidRecord)
        val held = i.stage.mode match {
          case m: ManifestMode.Vectors => m
          case _ => throw TransferFailure(Refusal.InvalidRecord,Some(w.kind))
        }
        val f = form(held.form)
        w.check(b.owner == i.source.owner && b.revision == RevisionId(i.source.id,g.revision) && b.profile == g.profile &&
          b.revisionBinding == w.revisionBinding(b.revision) && a.state == "sealed" && b.pieceCount == i.head.count &&
          a.appended == i.head.count && a.checked == a.appended && a.appendedDigest.hex == i.head.digest && v.digest == a.appendedDigest &&
          v.form == f && v.life == IndexLife(i.head.incarnation.epoch,true),Refusal.ManifestMismatch)
        // The head that the source's switch replaced is its compare-and-swap precondition: no target ever held it and the manifest has no
        // record of it, so an installation carries no `previous` (the importers refuse one).
        val (run,fence) = b.origin match {
          case PreparationOrigin.Claimed(run,fence) => (Some(run),Some(fence))
          case PreparationOrigin.PublishedFill => (None,None)
        }
        val binding = IndexBinding(b.revision,b.revisionBinding,b.targetEpoch,b.indexingEpoch,None,run,fence,a.appended,Some(a.appendedDigest),a.checked)
        val status = policy(w,i.source,g) match {
          case IndexPolicy.Held(_) => InstallationState.Held
          case _ => InstallationState.Installed
        }
        (status,Some(held.profile.id),Some(held.profile.space.id),Some(binding),Some(f))
      case None => (InstallationState.Installed,None,None,None,None)
    }
    (Record.IndexInstallation(i.id,i.head.incarnation.epoch,profile,space,i.stage.spec.owners.toVector,i.head.admissionOwner,state,
      i.head.count,Digest.parse(i.head.digest),desc,binding,i.stage.spec.rule,vector),proof.field)
  }

  def description(w: Read,i: Installed): Library.Description = {
    w.orders(Library.Descriptions -> Vector("namespace","root"))
    val d = w.need(w.lib.description(i.id.namespace,i.head.root))
    w.check(d.source == i.id.session && d.epoch == i.head.incarnation.epoch,Refusal.ManifestMismatch)
    d
  }

  def omission(w: Read,source: Source): Option[Record.IndexOmission] =
    currentGeneration(w,source).flatMap(g => latest(w,source.id,g.id).flatMap(a => a.receipt.map { receipt =>
      val b = a.binding
      w.orders(Library.Heads -> Vector("namespace","source_id"),Library.Lives -> Vector("namespace","source_id"))
      val life = w.lib.life(pieces,source.id)
      w.check(a.state == "not-indexable" && a.installed.isEmpty && b.owner == source.owner && b.profile == g.profile &&
        b.revision == RevisionId(source.id,g.revision) && b.revisionBinding == w.revisionBinding(b.revision) &&
        receipt.remaining == IndexLife(life.epoch,life.live) && w.head(pieces,source.id).isEmpty,Refusal.ManifestMismatch)
      Record.IndexOmission(pieces,source.id,g.id,a.number,b,w.need(a.reason,Refusal.InvalidRecord),receipt)
    }))

  private def pieceAddress(w: Read,i: Installed,slot: Int): Library.Address = {
    w.orders(Library.Ranges -> Vector("namespace","token","first"),Library.Parts -> Vector("namespace","part"),
      Library.Pieces -> Vector("namespace","part","slot"),Library.Verified -> Vector("namespace","token","ordinal"))
    w.check(slot >= 0 && slot < i.head.count,Refusal.InvalidDensity)
    val a = w.need(w.lib.address(i.id.namespace,i.head.pin.id,slot),Refusal.InvalidDensity)
    val end = a.first.toLong+a.count
    w.check(end <= i.head.count,Refusal.InvalidDensity)
    if (slot == a.first || slot+1 == end) {
      val next = w.lib.nextRange(i.id.namespace,i.head.pin.id,a.first)
      w.check(if (end == i.head.count) next.isEmpty else next.contains(Math.toIntExact(end)),Refusal.InvalidDensity)
    }
    a
  }
  def piece(w: Read,i: Installed,slot: Int): (Record.IndexPiece,Vector[PreparedField]) = {
    val ns = i.id.namespace
    val address = pieceAddress(w,i,slot)
    val store = w.need(w.lib.piece(ns,address,i.stage.mode),Refusal.InvalidDensity)
    val id = store.id
    w.check(w.lib.verifiedSlot(ns,i.head.pin.id,slot).contains(id),Refusal.InvalidDensity)
    val raw = w.need(w.lib.proveBody(ns,address,BlockBytes),Refusal.InvalidDensity)
    val bodyRef = ValueRef(raw.length,Digest(raw.digest))
    val p = i.g.map(g => w.archivePiece(g,UUID.fromString(id),slot))
    p match {
      case None =>
        val expected = w.headProjection(i.source).chunks.toVector
        w.check(expected.size == i.head.count,Refusal.ManifestMismatch)
        val in = expected(slot)
        w.check(in.id == store.id && in.provenance == store.provenance && in.segments == store.segments &&
          raw.inline.contains(utf8(in.text)),Refusal.ManifestMismatch)
      case Some(p) =>
        val (archiveId,session,summary,tags,body) = w.archiveEvidence(p.id)
        w.check(archiveId == p.id && session == i.id.session && body == bodyRef &&
          store.provenance == ChunkProvenance("piece",None,None,None) && store.segments.size == 3 &&
          store.segments(1) == summary && store.segments(2) == tags.mkString(" "),Refusal.ManifestMismatch)
        // Segment text is already admitted for lexical analysis; it independently must equal the archive body.
        w.check(textRef(w,store.segments.head) == bodyRef,Refusal.ManifestMismatch)
    }
    val (legacy,rank) = store.ordinal match {
      case HeldOrdinal.Dense => (false,None)
      case HeldOrdinal.Legacy(rank) => (true,rank)
    }
    w.check(store.postingMatches,Refusal.InvalidPosting)
    val origin = p.fold(i.id.subject)(x => IndexSubject.Publication(x.origin))
    val terms = LexicalRule.analyze(store.segments).postings.map(t => CountedWord(t.term.text,t.frequency))
    val postings = PostingEvidence.fromWords(i.source.owner,i.source.id,origin,id,terms)
    val k = indexKey(Kind.IndexPiece,i.id,Vector(Part.Num(slot),Part.Text(id)))
    val body = raw.inline.fold[Value](Value.Blocked(ValueForm.Opaque,bodyRef))(Value.Opaque.apply)
    val b = Option.when(raw.inline.isEmpty)(PreparedField(Entry(k,ValueField.Body,ValueForm.Opaque,bodyRef,locator(k)),Grid.Raw))
    val (provenance,pf) = field(w,k,ValueField.Provenance,Value.SemanticJson(provenanceJson(store.provenance)),Grid.Datum)
    val (segments,sf) = field(w,k,ValueField.Segments,Value.SemanticJson(segmentsJson(store.segments)),Grid.Datum)
    val vector = store.vector.fold(VectorBits.Absent)(words => VectorBits.Present(words.size,words))
    (Record.IndexPiece(i.id,slot,id,p,rank,legacy,vector,body,provenance,segments,postings),Vector(b,pf,sf).flatten)
  }

  def pieceWindow(w: Read,i: Installed,entry: Entry,window: Window): Bytes = {
    val (slot,id) = entry.parent.parts.takeRight(2) match {
      case Vector(Part.Num(n),Part.Text(id)) => (Math.toIntExact(n),id)
      case _ => throw TransferFailure(Refusal.InvalidRecord,Some(w.kind))
    }
    val address = pieceAddress(w,i,slot)
    val ns = i.id.namespace
    w.check(w.lib.verifiedSlot(ns,i.head.pin.id,slot).contains(id) && w.lib.chunkId(ns,address).contains(id),Refusal.InvalidDensity)
    val offset = window match {
      case Window.Raw(offset) if entry.field == ValueField.Body => offset
      case Window.Datum(offset) if entry.field == ValueField.Provenance || entry.field == ValueField.Segments => offset
      case _ => throw TransferFailure(Refusal.InvalidBytes,Some(w.kind))
    }
    w.check(offset >= 0 && offset % BlockBytes == 0 && offset < entry.ref.length && entry.ref.length > BlockBytes,Refusal.InvalidBytes)
    val size = math.min(BlockBytes,entry.ref.length-offset).toInt
    val out = entry.field match {
      case ValueField.Body => w.need(w.lib.bodyWindow(ns,address,entry.ref.length,offset,size),Refusal.InvalidBytes).toVector
      case field =>
        val value = field match {
          case ValueField.Provenance =>
            val raw = w.need(w.lib.field(ns,address,Library.PieceField.Provenance),Refusal.InvalidBytes)
            provenanceJson(Library.provenance(raw))
          case ValueField.Segments =>
            val raw = w.need(w.lib.field(ns,address,Library.PieceField.Segments),Refusal.InvalidBytes)
            segmentsJson(Library.segments(raw))
          case _ => throw TransferFailure(Refusal.InvalidBytes,Some(w.kind))
        }
        val bytes = canonicalJson(value)
        w.check(bytes.size == entry.ref.length && Digest.hash(bytes) == entry.ref.sha256,Refusal.InvalidBytes)
        bytes.slice(offset.toInt,offset.toInt+size)
    }
    w.check(out.size == size,Refusal.InvalidBytes)
    out
  }
}

private[chronicle] object PostgresFrozenTransferSearchEvidence {
  private val RestoreJournal = "ch_held_restore_preparation"
  private val RestoreAnchorRows = 2 // Include an equal-key lookahead; ambiguity is a layout refusal.
  private val RestoreAuthorityPrefix = "held/" // HeldPiecesWork.seal binds the attempt into the native build authority.
  private val RestoreToastExpansion = 256L // Each LZ4/PGLZ match expands by less than this ratio, including length bytes.
  private val RestoreProfileReads = 4 // Renderer: stored size, optional expansion size, numeric bounds, text.
  // Allow for detoasting and intermediate copies of the scalar comparisons and repeated profile extraction.
  private val RestoreWitnessCopies = 32L
  private[chronicle] val RestoreSizing = """SELECT version COLLATE pg_catalog."C"=? AND stage_id COLLATE pg_catalog."C"=?,
    pg_catalog.pg_column_size(checkpoint)::bigint,pg_catalog.pg_column_compression(checkpoint)"""
  private[chronicle] def restoreAnchor(table: String): String = s"""WITH anchor AS MATERIALIZED (
    SELECT attempt,version,stage_id,checkpoint FROM ONLY $table
    WHERE stage_id IS NOT NULL AND (session_id,epoch,version)>=(?::uuid,?::bigint,?::text)
      AND (session_id,epoch,version)<=(?::uuid,?::bigint,?::text)
    ORDER BY session_id,epoch,version LIMIT $RestoreAnchorRows)"""

  final case class Attempt(number: Int,state: String,binding: OmissionBinding,reason: Option[Omission],receipt: Option[OmissionReceipt],
    stage: Option[String],installed: Option[String],appended: Int,appendedDigest: Digest,checked: Int) {
    override def toString: String = "SearchAttempt(<redacted>)"
  }
  final case class Installed(id: IndexId,source: Source,g: Option[Generation],head: Library.Head,stage: Library.Stage) {
    override def toString: String = "SearchInstallation(<redacted>)"
  }
  def form(f: ManifestVectorForm): HeldVectorForm = f match {
    case ManifestVectorForm.Float32 => HeldVectorForm.Float32
    case ManifestVectorForm.Float16 => HeldVectorForm.Float16
  }
  def indexKey(kind: Kind,id: IndexId,tail: Vector[Part] = Vector.empty): Key =
    Key(kind,Vector(Part.Text(id.namespace),Part.Id(id.session),Part.Subject(id.subject),Part.Text(id.version)) ++ tail)
  def locator(k: Key): Locator = Locator(k.parts.collect {
    case Part.Id(id) => Coordinate.Id(id)
    case Part.Num(n) => Coordinate.Number(n)
  })
  private def field(w: Read,k: Key,f: ValueField,v: Value,grid: Grid): (Value,Option[PreparedField]) = {
    val bytes = v match {
      case Value.Opaque(b) => b
      case Value.SemanticJson(j) => canonicalJson(j)
      case _ => throw TransferFailure(Refusal.InvalidRecord,Some(w.kind))
    }
    if (bytes.size <= BlockBytes) (v,None)
    else {
      val form = valueForm(k.kind,f)
      val ref = ValueRef(bytes.size.toLong,Digest.hash(bytes))
      (Value.Blocked(form,ref),Some(PreparedField(Entry(k,f,form,ref,locator(k)),grid)))
    }
  }
  private def textRef(w: Read,text: String): ValueRef = {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    var start = 0
    var length = 0L
    while (start < text.length) {
      val next = start + math.min(8192,text.length-start)
      val end = if (Character.isHighSurrogate(text.charAt(next-1))) next-1 else next
      w.budget.allocate(8L*(end-start)+128)
      val bytes = text.substring(start,end).getBytes(java.nio.charset.StandardCharsets.UTF_8)
      digest.update(bytes)
      length += bytes.length
      start = end
    }
    ValueRef(length,Digest(digest.digest().toVector))
  }
  private def provenanceJson(p: ChunkProvenance): Json = Json.obj("field" -> Json.fromString(p.field),
    "pointer" -> p.pointer.fold(Json.Null)(Json.fromString),"start" -> p.start.fold(Json.Null)(Json.fromInt),"end" -> p.end.fold(Json.Null)(Json.fromInt))
  private def segmentsJson(v: Vector[String]): Json = Json.fromValues(v.map(Json.fromString))
}

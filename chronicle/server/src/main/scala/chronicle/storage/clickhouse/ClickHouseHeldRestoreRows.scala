package chronicle.storage.clickhouse

import chronicle.*
import java.util.UUID
import io.circe.Json
import ponygirls.clickhouse.{Columns, Row as NativeRow}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.RuleId
import scala.util.control.NonFatal

/** Store the independent inputs of the seal. The neutral mapping derives all of its names; the
  * only difference in the effective mapping is the separately named, full replacement token. */
private[clickhouse] object ClickHouseHeldRestoreRows {
  import ChronicleKinds.{HeldRestore, HeldRestoreAnchor}
  import HeldRestoreJournal.*
  import HeldPiecesProof.{Binding, Fence, Pairs, Source}
  import Json.{arr, obj, fromString as text, fromLong as num, fromBoolean as flag}

  private def uuid(v: UUID): Json = text(v.toString)
  private def opt[A](v: Option[A])(f: A => Json): Json = v.fold(Json.Null)(f)
  private def life(v: Incarnation): Json = arr(num(v.epoch), flag(v.live))
  private def head(v: ManifestHead): Json = arr(text(v.pin.version), text(v.pin.id), text(v.metadataRevision))
  private def pairs(v: Pairs): Json = arr(num(v.count), text(v.digest))
  private def token(v: StageToken): Json = arr(text(v.namespace), text(v.source), life(v.incarnation), text(v.version), text(v.id))
  private def digest(v: String): Boolean = v.matches("[0-9a-f]{64}")
  private def tokenFor(t: StageToken, id: UUID, l: Incarnation, version: String): Boolean =
    t == StageToken(SessionProjection.piecesNamespace, id.toString, l, version, t.id) && l.live && l.epoch >= 0L &&
      version.matches("[0-9a-f-]{36}\\.[0-9a-f]{64}") && UUID.fromString(t.id).toString == t.id

  private def seal(b: Binding, attempt: UUID, p: Pairs, content: String): HeldPiecesProof.Seal = {
    val cursor = HeldPiecesJournal.Cursor(b.source.session, attempt, 0L, HeldPiecesJournal.Phase.Seal)
    HeldPiecesWork.seal(b, HeldPiecesWork.Row(cursor, b.source.generation, "", 0L,
      StageProgress(b.count, content), p, "", 0, true, None))
  }
  private def encode(id: UUID, row: Row): Json = {
    val proof = row.seal; val b = proof.binding; val s = b.source; val f = b.fence; val p = b.profile
    val fresh = proof.request; val t = row.effective.target; val content = fresh.held.contentDigest
    val complete = row.appended == StageProgress(b.count, content)
    require(row.cursor.session == id && s.session == id && row.cursor.attempt == proof.attempt && row.cursor.sequence >= 0 &&
      s.revision > 0 && s.lineage.exists(_.version >= 0) && b.form == ManifestVectorForm.Float32 &&
      b.count >= 0 && f.incarnation.live && f.incarnation.epoch >= 0 && f.expected.isEmpty &&
      f.consent.epoch >= 0 && f.target.forall(_.epoch >= 0) && digest(content) && proof.pairs.count >= 0 && digest(proof.pairs.digest))
    require(proof == seal(b, row.cursor.attempt, proof.pairs, content) && row.effective == fresh.copy(target = fresh.target.copy(replaces = t.replaces)))
    require(row.description.forall(_ == t.description) && (!row.stage.isDefined || row.description.isDefined) &&
      (row.stage.map(_.stage).toList ++ t.replaces).forall(tokenFor(_, id, t.incarnation, t.version)) &&
      !row.stage.exists(v => t.replaces.contains(v.stage)))
    require(row.pairs.count >= 0 && row.pairs.count <= proof.pairs.count && digest(row.pairs.digest) &&
      (if (row.pairs.count == 0) row.pairs == HeldPiecesWork.EmptyPairs && row.seek.isEmpty else row.seek.nonEmpty) &&
      row.seek.forall(v => digest(v.digest) && v.fixed.fold(digest(v.tag))(i => i >= 0 && v.tag.isEmpty)))
    require(row.appended.next >= 0 && row.appended.next <= b.count && digest(row.appended.digest) &&
      (row.appended.next != 0 || row.appended == StageProgress.Empty) &&
      (row.appended == StageProgress.Empty && row.verification.isEmpty || row.stage.nonEmpty) &&
      row.verification.forall(v => complete && v.checked >= 0 && v.checked <= b.count && v.sealedVersion == (v.checked == b.count)))
    require(row.phase match {
      case Phase.Description => row.cursor.sequence == 0 && row.description.isEmpty && row.pairs == HeldPiecesWork.EmptyPairs
      case Phase.Pairs => row.description.nonEmpty && row.pairs.count > 0 && row.stage.isEmpty
      case Phase.Begin => row.description.nonEmpty && row.pairs == proof.pairs && row.stage.isEmpty
      case Phase.Append => row.stage.nonEmpty && row.pairs == proof.pairs && row.appended.next < b.count && row.verification.isEmpty
      case Phase.Verify => row.stage.nonEmpty && row.pairs == proof.pairs && row.appended.next == b.count && !row.verification.exists(_.sealedVersion)
      case Phase.Sealed => row.stage.nonEmpty && row.pairs == proof.pairs && complete && row.verification.exists(_.sealedVersion)
      case Phase.ContentChanged => row.stage.nonEmpty && row.pairs == proof.pairs && row.appended.next == b.count && !complete && row.verification.isEmpty
      case Phase.Retired => true
    })
    require(row.receipt.forall(v => row.phase == Phase.Sealed && v.life == t.incarnation &&
      row.stage.exists(x => v.head.pin == ManifestPin(x.stage.version, x.stage.id)) && v == row.installed(v.life, v.head)))

    obj("attempt" -> uuid(proof.attempt), "sequence" -> num(row.cursor.sequence), "phase" -> text(row.phase.toString),
      "source" -> arr(uuid(s.session), uuid(s.firstRevision), text(s.owner), uuid(s.generation), num(s.revision), uuid(s.revisionBinding),
        opt(s.lineage)(l => arr(uuid(l.id), num(l.version)))),
      "profile" -> arr(text(p.profile), text(p.policy.toString), text(p.embedding.id), p.embedding.json, p.descriptor),
      "form" -> text(b.form.toString), "rule" -> arr(text(b.rule.name), num(b.rule.revision), text(b.rule.specSha256)), "count" -> num(b.count),
      "fence" -> arr(flag(f.enabled), opt(f.target)(v => arr(text(v.profile), num(v.epoch))), flag(f.consent.enabled), num(f.consent.epoch),
        text(f.deployment), life(f.incarnation), opt(f.expected)(head)),
      "content" -> text(content), "publicationPairs" -> pairs(proof.pairs), "replaces" -> opt(t.replaces)(token),
      "description" -> flag(row.description.nonEmpty), "pairs" -> pairs(row.pairs),
      "seek" -> opt(row.seek)(v => arr(opt(v.fixed)(i => num(i)), text(v.tag), text(v.digest))),
      "stage" -> opt(row.stage)(x => token(x.stage)), "appended" -> arr(num(row.appended.next), text(row.appended.digest)),
      "verification" -> opt(row.verification)(v => arr(num(v.checked), flag(v.sealedVersion))),
      "receipt" -> opt(row.receipt)(v => arr(life(v.life), head(v.head))))
  }
  extension (v: Json) {
    def str: String = v.asString.get
    def long: Long = v.asNumber.flatMap(_.toLong).get
    def int: Int = Math.toIntExact(v.long)
    def id: UUID = UUID.fromString(v.str)
    def yes: Boolean = v.asBoolean.get
    def at(i: Int): Json = v.asArray.get(i)
    def option[A](f: Json => A): Option[A] = Option.unless(v.isNull)(f(v))
    def incarnation: Incarnation = Incarnation(v.at(0).long, v.at(1).yes)
    def pinHead: ManifestHead = ManifestHead(ManifestPin(v.at(0).str, v.at(1).str), v.at(2).str)
    def stage: StageToken = StageToken(v.at(0).str, v.at(1).str, v.at(2).incarnation, v.at(3).str, v.at(4).str)
    def commitment: Pairs = Pairs(v.at(0).int, v.at(1).str)
  }
  private def decode(r: NativeRow): Row = {
    val data = Stored.fields(HeldRestore, r.body)
    def get(k: String) = data(k).get
    val s = get("source"); val p = get("profile"); val f = get("fence"); val rule = get("rule"); val attempt = get("attempt").id
    val source = Source(s.at(0).id, s.at(1).id, s.at(2).str, s.at(3).id, s.at(4).int, s.at(5).id,
      s.at(6).option(x => SessionProjection.LineagePin(x.at(0).id, x.at(1).int)))
    val profile = HeldPiecesWork.profile(p.at(0).str, p.at(2).str, p.at(3), p.at(1).str, p.at(4))
    val fence = Fence(f.at(0).yes, f.at(1).option(x => OwnerTarget(x.at(0).str, x.at(1).long)),
      ChronicleIndexing.Eligibility(f.at(2).yes, f.at(3).long), f.at(4).str, f.at(5).incarnation, f.at(6).option(_.pinHead))
    val b = Binding(source, profile, ManifestVectorForm.valueOf(get("form").str), RuleId(rule.at(0).str, rule.at(1).int, rule.at(2).str), get("count").int, fence)
    val proof = seal(b, attempt, get("publicationPairs").commitment, get("content").str)
    val t = proof.request.target
    val row = Row(Cursor(source.session, attempt, get("sequence").long), proof, proof.request.copy(target = t.copy(replaces = get("replaces").option(_.stage))),
      Phase.valueOf(get("phase").str), Option.when(get("description").yes)(t.description), get("pairs").commitment,
      get("seek").option(x => Seek(x.at(0).option(_.int), x.at(1).str, x.at(2).str)), get("stage").option(x => RestoreToken(x.stage)),
      StageProgress(get("appended").at(0).int, get("appended").at(1).str), get("verification").option(x => SealProgress(x.at(0).int, x.at(1).yes)), None)
    row.copy(receipt = get("receipt").option(x => row.installed(x.at(0).incarnation, x.at(1).pinHead)))
  }
  def entry(id: UUID, nonce: UUID, row: Row): NativeRow =
    NativeRow(HeldRestore.name, HeldRestore.key(id), encode(id, row).noSpaces, Columns.empty.copy(s1 = nonce.toString))

  def current(id: UUID, native: NativeRow): Row = try {
    val row = decode(native)
    require(entry(id, UUID.fromString(native.columns.s1), row) == native)
    row
  } catch { case NonFatal(_) => Stored.broken(HeldRestore) }

  def anchorKey(id: UUID, life: Incarnation, version: String): String = HeldRestoreAnchor.key(id, life.epoch, Wire.hash(version))
  def anchorEntry(id: UUID, t: StageToken): NativeRow = {
    require(tokenFor(t, id, t.incarnation, t.version))
    NativeRow(HeldRestoreAnchor.name, anchorKey(id, t.incarnation, t.version), token(t).noSpaces, Columns.empty)
  }
  def anchor(id: UUID, life: Incarnation, version: String, native: NativeRow): StageToken = try {
    val t = io.circe.parser.parse(native.body).toOption.get.stage
    require(tokenFor(t, id, life, version) && anchorEntry(id, t) == native)
    t
  } catch { case NonFatal(_) => Stored.broken(HeldRestoreAnchor) }
}

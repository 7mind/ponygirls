package chronicle.storage.transfer

import Manifest.*
import chronicle.ResumableSha256
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import scala.util.control.NonFatal

/** Logical evidence shared by importers. No stage addresses, product aliases or native commit tokens. */
private[chronicle] object ImportClosure {
  /** The fixed block grid starts at zero. Its last window is exactly the remainder of ref.length. */
  final case class BlockObligation(binding: Digest, parent: Key, field: ValueField, form: ValueForm, ref: ValueRef)
  /** Nonterminal checkpoints are on the contract grid: SHA chaining words and count, never a payload tail. */
  final case class BlockProgress(obligation: BlockObligation, offset: Long, sha: Bytes)
  enum BlockResult {
    case Continue(position: BlockProgress)
    case Complete(obligation: BlockObligation)
  }
  /** Exact keys and each of the four alternate identities in Manifest.Link are indexed point probes.
    * Only an actual staged record can discharge one (not a prospective product or a declared key alone). */
  final case class ClosureProbe(binding: Digest, from: Key, target: Link)
  /** Heads of independently ordered obligation and observation streams. None is exhaustion, not a skipped key. */
  final case class CoverageStep(kind: Kind, previous: Option[Key], expected: Option[Key], actual: Option[Key])

  /** The control owns 57. StagedGeneration belongs to the publication importer despite its wire family. */
  enum FamilyOrder { case Authority, Registry, Archive, Work, Publication, Search }

  def family(kind: Kind): Option[FamilyOrder] = kind match {
    case Kind.ValueBlock => None
    case Kind.StagedGeneration => Some(FamilyOrder.Publication)
    case other => Some(FamilyOrder.valueOf(other.family.toString))
  }
  def obligations(binding: Digest, row: Record): Vector[BlockObligation] = values(row).collect {
    case (field, Value.Blocked(form, ref)) =>
      demand(valueForm(row.kind, field) == form && ref.length > BlockBytes, Refusal.InvalidBytes, Some(row.kind))
      BlockObligation(binding, key(row), field, form, ref)
  }
  def begin(o: BlockObligation): BlockProgress = BlockProgress(o, 0L, ResumableSha256().state.toVector)

  /** A point merge in both directions. The store saves Continue with the block and the page's receipt;
    * a completed obligation has no saved SHA state (in particular, no uncompressed final tail). */
  def append(o: BlockObligation, p: BlockProgress, binding: Digest, block: Record.ValueBlock): BlockResult = {
    def checked(ok: Boolean): Unit = demand(ok, Refusal.InvalidBytes, Some(Kind.ValueBlock))
    checked(p.obligation == o && binding == o.binding && o.parent == block.parent && o.field == block.field &&
      valueForm(o.parent.kind, o.field) == o.form && p.offset == block.offset && p.offset >= 0 && p.offset < o.ref.length &&
      p.offset % BlockBytes == 0 && block.bytes.size == (o.ref.length - p.offset).min(BlockBytes))
    val hash = try ResumableSha256.resume(p.sha.toArray) catch { case NonFatal(_) => throw TransferFailure(Refusal.InvalidBytes, Some(Kind.ValueBlock)) }
    checked(hash.length == p.offset)
    hash.update(block.bytes.toArray)
    if (hash.length == o.ref.length) {
      checked(Digest(hash.digest.toVector) == o.ref.sha256); BlockResult.Complete(o)
    } else BlockResult.Continue(BlockProgress(o, hash.length, hash.state.toVector))
  }
  def probes(binding: Digest, row: Record): Vector[ClosureProbe] = links(row).map(ClosureProbe(binding, key(row), _))
  def alternate(row: Record): Vector[Link] = row match {
    case r: Record.Generation => Vector(Link.Generation(r.id.id))
    case r: Record.Passage => Vector(Link.PassageAt(r.origin, r.position), Link.PassageId(r.origin, r.id))
    case r: Record.Piece => Vector(Link.PieceId(r.id.origin, r.id.id))
    case _ => Vector.empty
  }
  def close(probe: ClosureProbe, found: Option[(Digest, Record)]): Unit = demand(found.exists { (binding, record) =>
    binding == probe.binding && (probe.target == Link.Exact(key(record)) || alternate(record).contains(probe.target))
  }, Refusal.MissingLink, Some(probe.from.kind))

  def cover(step: CoverageStep): Option[Key] = {
    demand(step.previous.forall(_.kind == step.kind) && step.expected == step.actual && step.actual.forall(k => k.kind == step.kind && step.previous.forall(keyOrder.lt(_, k))),
      Refusal.InvalidDensity, Some(step.kind))
    step.actual
  }

  /** Check canonical JSON from the exact block stream. No array of pairs, object or decimal is built. Only
    * one string token and one preceding key per open object are retained. The caller admits byte work before
    * opening the stream. Numbers are validated as the plain, trailing-zero-stripped decimal of canonicalJson. */
  def semantic(o: BlockObligation, windows: Iterator[Bytes], maxBytes: Long): Unit = {
    val kind = Some(o.parent.kind)
    demand(o.form == ValueForm.SemanticJson, Refusal.InvalidRecord, kind)
    demand(o.ref.length <= maxBytes, Refusal.Limit, kind)
    val hash = new ByteCheck(o.ref)
    val input = windows.flatMap { bytes => hash.block(hash.offset, bytes); bytes.iterator.map(_ & 255) }.buffered
    def peek = input.headOption.getOrElse(-1)
    def bad(): Nothing = throw TransferFailure(Refusal.InvalidBytes, kind)
    def take(): Int = if (input.hasNext) input.next() else bad()
    def eat(c: Int): Unit = if (take() != c) bad()
    def string(): String = {
      val buf = new ByteArrayOutputStream
      eat('"'); buf.write('"')
      var end = false
      while (!end) { val c = take(); buf.write(c); if (c == '\\') buf.write(take()) else end = c == '"' }
      val bytes = buf.toByteArray
      val text = try UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString catch { case NonFatal(_) => bad() }
      val json = io.circe.parser.parse(text).toOption.getOrElse(bad())
      if (!canonicalJson(json).iterator.sameElements(bytes.iterator)) bad()
      json.asString.getOrElse(bad())
    }
    def digit(c: Int): Boolean = c >= '0' && c <= '9'
    def number(): Unit = {
      val negative = peek == '-'; if (negative) take()
      val zero = peek == '0'
      if (zero) take() else { if (!digit(peek)) bad(); while (digit(peek)) take() }
      if (peek == '.') {
        take(); if (!digit(peek)) bad()
        var last = -1; while (digit(peek)) last = take(); if (last == '0') bad()
      } else if (negative && zero) bad()
    }
    def value(depth: Int): Unit = {
      demand(depth <= 64, Refusal.Limit, kind)
      peek match {
        case 'n' => "null".foreach(c => eat(c))
        case 't' => "true".foreach(c => eat(c))
        case 'f' => "false".foreach(c => eat(c))
        case '"' => string(); ()
        case '[' | '{' =>
          val obj = take() == '{'; val end = if (obj) '}' else ']'
          var last = Option.empty[String]
          def element(): Unit = {
            if (obj) { val k = string(); if (last.exists(!textOrder.lt(_, k))) bad(); last = Some(k); eat(':') }
            value(depth + 1)
          }
          if (peek != end) { element(); while (peek == ',') { take(); element() } }; eat(end)
        case _ => number()
      }
    }
    value(0); if (input.hasNext) bad(); hash.finish()
  }
}

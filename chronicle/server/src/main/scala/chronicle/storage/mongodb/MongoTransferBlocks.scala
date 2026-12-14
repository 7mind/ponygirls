package chronicle.storage.mongodb

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.ImportClosure.*
import ponygirls.mongodb.{Doc, ReadUnit, Stored, WriteUnit}

/** A small independent progress document avoids rewriting the parent's native BSON on every full grid window. */
private[mongodb] object MongoTransferBlocks {
  import MongoTransferStage.{checked, id}
  private val progress = MongoTransferJournal.control
  private def name(parent: Key, field: ValueField) = "block/" + id(parent) + "/" + field.ordinal
  private def position(b: BlockObligation, offset: Long, sha: Option[Bytes]) = Doc("_id" -> Doc.text(name(b.parent,b.field)),
    "binding" -> Doc.bytes(b.binding.bytes.toArray), "form" -> Doc.text(b.form.toString), "length" -> Doc.long(b.ref.length),
    "digest" -> Doc.bytes(b.ref.sha256.bytes.toArray), "at" -> Doc.long(offset), "sha" -> Doc.optional(sha)(v => Doc.bytes(v.toArray)))
  def progressBytes(b: BlockObligation): Long = MongoTransferStage.size(position(b, 0, Some(begin(b).sha)))
  def advancedBytes(b: BlockObligation, end: Long): Long =
    if (end == b.ref.length) MongoTransferStage.size(position(b, end, None)) else progressBytes(b)
  def start(unit: WriteUnit, b: BlockObligation): Unit = progress.in(unit).insert(position(b, 0, Some(begin(b).sha)))
  private def read(unit: ReadUnit, binding: Digest, parent: Key, field: ValueField): (BlockObligation, Long, Option[Bytes]) = {
    val in = progress.in(unit).get(name(parent,field)).map(Stored(progress.name, _)).getOrElse(throw TransferFailure(Refusal.InvalidBytes, Some(parent.kind)))
    checked(in.bytes("binding").toVector == binding.bytes, Refusal.WrongReservation, parent.kind)
    val b = BlockObligation(binding,parent,field,valueForm(parent.kind,field),ValueRef(in.long("length"),Digest(in.bytes("digest").toVector)))
    checked(in.text("form") == b.form.toString, Refusal.InvalidBytes, parent.kind)
    (b, in.long("at"), Option.unless(in.document.get("sha").isNull)(in.bytes("sha").toVector))
  }
  def copy(unit: WriteUnit, binding: Digest, block: Record.ValueBlock): Unit = {
    val (b, at, sha) = read(unit, binding, block.parent, block.field)
    append(b, BlockProgress(b, at, sha.getOrElse(throw TransferFailure(Refusal.InvalidBytes, Some(Kind.ValueBlock)))), binding, block) match {
      case BlockResult.Continue(next) => progress.in(unit).put(position(b, next.offset, Some(next.sha)))
      case _: BlockResult.Complete => progress.in(unit).put(position(b, b.ref.length, None))
    }
  }
  def windows(b: BlockObligation, view: MongoTransferKindSeam.StageView): Iterator[Bytes] =
    Iterator.iterate(0L)(_ + BlockBytes).takeWhile(_ < b.ref.length).map(at => view.block(b.parent, b.field, at).bytes)
  def validate(unit: ReadUnit, view: MongoTransferKindSeam.StageView, b: BlockObligation): Unit = {
    checked(read(unit, b.binding, b.parent, b.field) == ((b, b.ref.length, None)), Refusal.InvalidBytes, b.parent.kind)
    if (b.form == ValueForm.SemanticJson) semantic(b, windows(b, view), view.bounds.bytes)
  }
  def forget(unit: WriteUnit, b: BlockObligation): Unit = checked(progress.in(unit).delete(name(b.parent,b.field)), Refusal.InvalidBytes, b.parent.kind)
}

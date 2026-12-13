package chronicle.storage.mongodb

import chronicle.{ProblemPassages, ProblemRows, PublicationFixtures}
import chronicle.storage.transfer.Manifest.*
import io.circe.Json

private[mongodb] object MongoTransferPublicationImportCut {
  /** Logical cut of a long, single open passage. A retired pin carries the cut but no longer
    * carries the millions of rows of its original payload. Only the bounded tail is materialized. */
  def retired(row: Record.Generation, horizon: Int): Vector[Record] = {
    val source = row.id.session
    val generation = row.id.id
    val windows = 145000
    val step = ProblemPassages.maximumWindowFragments
    val pieces = windows.toLong * step
    val end = pieces.toInt - 1
    def msg(i: Int): String = s"m$i"
    def span(i: Int): Json = Json.obj("messageId" -> Json.fromString(msg(i)), "messagePosition" -> Json.fromInt(i),
      "start" -> Json.fromInt(0), "end" -> Json.fromInt(1))
    def point(i: Int, byte: Int): Json = Json.obj("messageId" -> Json.fromString(msg(i)), "messagePosition" -> Json.fromInt(i), "byteOffset" -> Json.fromInt(byte))
    val first = ProblemPassages.Source((0 until step).map(i => PublicationFixtures.message(msg(i), i, "x")).toList)
      .next(ProblemPassages.SourceCursor.start).get
    val opened = ProblemPassages.accept(ProblemPassages.State.start(source, generation), first,
      ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), first.terminal, false, "long task", Nil))))
    val id = opened.state.open.get.passage.id
    val passage = Json.obj("id" -> Json.fromString(id.toString), "ordinal" -> Json.fromInt(0), "initialSummary" -> Json.fromString("long task"),
      "summary" -> Json.fromString("long task"), "tags" -> Json.arr(), "start" -> point(0, 0), "end" -> point(end, 1), "sourceBytes" -> Json.fromLong(pieces),
      "spanCount" -> Json.fromLong(pieces), "pieceCount" -> Json.fromLong(pieces))
    val state = ProblemPassages.restore(Json.obj("nextSource" -> Json.obj("messagePosition" -> Json.fromInt(end), "utf16Offset" -> Json.fromInt(1), "byteOffset" -> Json.fromInt(1)),
      "nextPassageOrdinal" -> Json.fromInt(1), "nextPieceOrdinal" -> Json.fromLong(pieces), "open" -> Json.obj("passage" -> passage,
        "lastSpan" -> span(end), "sourceTail" -> Json.arr((end + 1 - ProblemPassages.maximumTailFragments to end).map(i =>
          Json.obj("span" -> span(i), "role" -> Json.fromString("user"), "text" -> Json.fromString("x")))*))), source, generation)
    val last = ProblemPassages.SourceSpan(msg(end), end, 0, 1)
    val checked = ProblemRows.Validation.Snapshot(Some(end -> 1), 1, 0, pieces,
      Some(ProblemRows.Validation.Open(id, 0, pieces, pieces, pieces - 1L, Some(last))), Vector.empty, Vector.empty)
    val cut = ProblemRows.Cut(windows, horizon, state, 0L, checked, Vector.tabulate(windows + 1)(n => n.toLong * step))
    val raw = canonicalJson(ProblemRows.Cut.json(cut))
    require(raw.size > BlockBytes)
    val held = row.copy(passageCount = 1L, lineage = row.lineage.map(_.copy(pieces = pieces + step, lastWindow = Some(cut.window),
      cut = Some(Value.Blocked(ValueForm.SemanticJson, ValueRef(raw.size.toLong, Digest.hash(raw)))))))
    held +: raw.grouped(BlockBytes).zipWithIndex.map { (bytes, i) =>
      Record.ValueBlock(key(held), ValueField.Cut, BlockBytes.toLong * i, bytes)
    }.toVector
  }
}

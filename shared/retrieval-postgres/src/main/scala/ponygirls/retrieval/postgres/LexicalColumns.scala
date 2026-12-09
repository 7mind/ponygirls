package ponygirls.retrieval.postgres

import ponygirls.retrieval.InputChunk
import ponygirls.retrieval.lexical.{LexicalRule, Position, Stream}

/** Each term's slice in a stream is [starts[slot], starts[slot+1]), with SQL's one-based indices.
  * Packing the segment and raw ordinal preserves pair order; neither a stop nor a field boundary is lost. */
private[postgres] object LexicalColumns {
  val names=List("lex_build","segments","terms","frequencies","lex_keys","plain_starts","plain_places","parts_starts","parts_places")
  val columns=names.mkString(",")
  def qualified(alias: String): String = names.map(name => s"$alias.$name").mkString(",")
  def values(chunk: InputChunk): List[Jdbc.Value] = {
    val segments=Jdbc.BytesArray(chunk.segments.map(Jdbc.bytes))
    val postings=LexicalRule.analyze(chunk.segments).postings
    def packed(p: Position): Long = (p.segment.toLong<<32) | p.ordinal.toLong
    def stream(s: Stream): List[Jdbc.Value] = {
      val starts=postings.scanLeft(1)((n,p) => Math.addExact(n,p.positions(s).size))
      List(Jdbc.Ints(starts),Jdbc.Longs(postings.flatMap(_.positions(s).map(packed))))
    }
    List(segments,Jdbc.BytesArray(postings.map(p => Jdbc.bytes(p.term.text))),Jdbc.Longs(postings.map(_.frequency)),
      Jdbc.BytesArray(postings.map(_.term.prefilterKey)))++stream(Stream.Plain)++stream(Stream.Parts)
  }
}

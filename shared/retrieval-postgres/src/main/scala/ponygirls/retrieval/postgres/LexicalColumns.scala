package ponygirls.retrieval.postgres

import java.io.{ByteArrayOutputStream, DataOutputStream}
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.retrieval.InputChunk
import ponygirls.retrieval.lexical.{LexicalRule, Position, Stream}

/** Each term's slice in a stream is [starts[slot], starts[slot+1]), with SQL's one-based indices.
  * Packing the segment and raw ordinal preserves pair order; neither a stop nor a field boundary is lost. */
private[postgres] object LexicalColumns {
  val names=List("lex_build","segments","terms","frequencies","lex_keys","plain_starts","plain_places","parts_starts","parts_places")
  val columns=names.mkString(",")
  def qualified(alias: String): String = names.map(name => s"$alias.$name").mkString(",")
  /** Length-prefixed UTF-8 fields; neither NUL nor an empty field is a delimiter. A single bytea also keeps a
    * page/claim read within the JDBC deadline guard, without a lazy result-set array handle. */
  private def segmentBytes(fields: Vector[String]): Array[Byte] = {
    val bytes=new ByteArrayOutputStream; val out=new DataOutputStream(bytes)
    fields.foreach { s => val raw=Jdbc.bytes(s); out.writeInt(raw.length); out.write(raw) }
    bytes.toByteArray
  }
  def readSegments(bytes: Array[Byte]): Vector[String] = {
    val in=ByteBuffer.wrap(bytes); val fields=Vector.newBuilder[String]
    while(in.hasRemaining) {
      val length=in.getInt(); require(length>=0 && length<=in.remaining(),"invalid stored lexical field")
      fields+=UTF_8.newDecoder().decode(in.slice(in.position(),length)).toString
      in.position(in.position()+length)
    }
    fields.result()
  }
  def values(chunk: InputChunk): List[Jdbc.Value] = values(chunk.segments)
  def values(fields: Vector[String]): List[Jdbc.Value] = {
    val segments=segmentBytes(fields)
    val postings=LexicalRule.analyze(fields).postings
    def packed(p: Position): Long = (p.segment.toLong<<32) | p.ordinal.toLong
    def stream(s: Stream): List[Jdbc.Value] = {
      val starts=postings.scanLeft(1)((n,p) => Math.addExact(n,p.positions(s).size))
      List(Jdbc.Ints(starts),Jdbc.Longs(postings.flatMap(_.positions(s).map(packed))))
    }
    List(segments,Jdbc.BytesArray(postings.map(p => Jdbc.bytes(p.term.text))),Jdbc.Longs(postings.map(_.frequency)),
      Jdbc.BytesArray(postings.map(_.term.prefilterKey).distinctBy(_.toVector)))++stream(Stream.Plain)++stream(Stream.Parts)
  }
}

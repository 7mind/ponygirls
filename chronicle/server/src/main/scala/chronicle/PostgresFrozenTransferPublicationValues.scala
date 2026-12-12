package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferRead.*
import PostgresFrozenTransferPublicationSql.*
import PostgresTransferBlockSeam.*
import PostgresTransferFence.ReadSession
import PostgresTransferRenderSeam.Renderer
import java.nio.ByteBuffer
import java.util.UUID
import scala.util.control.NonFatal
import io.circe.Json

private[chronicle] final class PostgresFrozenTransferPublicationValues(renderer: Renderer) {
  import PostgresFrozenTransferPublicationValues.*

  def semantic(s: ReadSession,k: Key,field: ValueField,datum: Query,budget: Budget): Material = {
    val a = renderer.admit(s,k.kind,datum)
    budget.charge(a.nativeCharge.expandedBytes)
    val proof = a.prove()
    val (value,fields) = referenced(k,field,ValueForm.SemanticJson,proof.ref,Grid.Datum)(Value.SemanticJson(proof.json))
    Material(value,fields,Some(proof.json),a.nativeCharge.expandedBytes)
  }
  def semanticWindow(s: ReadSession,k: Key,datum: Query,ref: ValueRef,offset: Long): Bytes =
    renderer.admit(s,k.kind,datum).window(ref,offset)

  private def rawLength(s: ReadSession,k: Key,datum: Query): Long = {
    val length = found(s,Query(s"WITH datum(value) AS MATERIALIZED (${datum.sql}) SELECT pg_catalog.octet_length(value)::bigint FROM datum",
      datum.args),k.kind)(_.getLong(1))
    // convert_to, SHA, JDBC (possibly hex), array and v1 byte-vector copies. The length probe is raw text size.
    val copies = 32L
    PostgresTransferFrozenBudget.reserve(k.kind,PostgresTransferFrozenBudget.multiply(k.kind,length,copies))
    requireRead(length >= 0 && length <= NativeBytes,Refusal.Limit,k.kind)
    length
  }

  def raw(s: ReadSession,k: Key,datum: Query,budget: Budget): Material = {
    val n = rawLength(s,k,datum)
    budget.charge(n)
    if (n <= BlockBytes) {
      val bytes = found(s,Query(s"WITH datum(value) AS MATERIALIZED (${datum.sql}) SELECT pg_catalog.convert_to(value,'UTF8') FROM datum",datum.args),k.kind)(_.getBytes(1))
      requireRead(bytes != null && bytes.length == n,Refusal.InvalidBytes,k.kind)
      Material(Value.Opaque(bytes.toVector),Vector.empty,None,n)
    } else {
      val ref = ValueRef(n,found(s,Query(s"""WITH datum(value) AS MATERIALIZED (${datum.sql})
        SELECT pg_catalog.sha256(pg_catalog.convert_to(value,'UTF8')) FROM datum""",datum.args),k.kind)(r => Digest(r.getBytes(1).toVector)))
      val field = ValueField.Summary
      Material(Value.Blocked(ValueForm.Opaque,ref),Vector(PreparedField(Entry(k,field,ValueForm.Opaque,ref,locator(k)),Grid.Raw)),None,n)
    }
  }

  def rawWindow(s: ReadSession,k: Key,datum: Query,ref: ValueRef,offset: Long): Bytes = {
    requireRead(ref.length > BlockBytes && offset >= 0 && offset < ref.length && offset % BlockBytes == 0,Refusal.InvalidBytes,k.kind)
    val length = rawLength(s,k,datum)
    requireRead(length == ref.length,Refusal.InvalidBytes,k.kind)
    val n = math.min(BlockBytes.toLong,length-offset).toInt
    val (bytes,whole) = found(s,Query(s"""WITH datum(value) AS MATERIALIZED (${datum.sql}),
      raw(bytes) AS MATERIALIZED (SELECT pg_catalog.convert_to(value,'UTF8') FROM datum)
      SELECT pg_catalog.substr(bytes,?,?),pg_catalog.sha256(bytes) FROM raw""",datum.args ++ Seq((offset+1).toInt,n)),k.kind) {
      r => r.getBytes(1) -> Digest(r.getBytes(2).toVector)
    }
    requireRead(whole == ref.sha256 && bytes.length == n,Refusal.InvalidBytes,k.kind)
    bytes.toVector
  }

  def pieceEvidence(s: ReadSession,k: Key,id: PieceId,payload: Material,budget: Budget): (VectorBits,Option[LegacySearch]) = {
    val kind = k.kind
    val data = payload.json.getOrElse(throw TransferFailure(Refusal.InvalidRecord,Some(kind)))
    val g = generation(s,id.origin,kind,budget.charge)
    val chunk = try Wire.decode(api.Chunk.codecJson,data) catch { case NonFatal(_) => throw TransferFailure(Refusal.InvalidRecord,Some(kind)) }
    requireRead(chunk.id == id.id && chunk.sessionId == g.session,Refusal.InvalidRecord,kind)
    val sources = s.table("ch_sources")
    val ownerSize = found(s,Query(s"SELECT ${charge(accountFieldBytes("owner"))} FROM ONLY $sources WHERE id=?",Seq(g.session)),kind)(_.getLong(1))
    budget.charge(ownerSize)
    val (owner,published) = found(s,Query(s"SELECT owner,published FROM ONLY $sources WHERE id=?",Seq(g.session)),kind)(r => r.getString(1) -> Option(uuid(r,2)))
    val held = flatStage(s,g.id) || currentHolds(s,g,published,id.ordinal)
    requireRead(owner != null,Refusal.MissingLink,kind)
    val registered = s"""FROM ONLY ${s.table("ch_index_profiles")} p
      JOIN ONLY ${s.table("ch_embedding_spaces")} e ON e.id=p.embedding_space WHERE p.profile=?"""
    val registryBytes = charge(packedBytes("e.descriptor"),accountFieldBytes("e.id"),accountFieldBytes("e.vector_form"))
    budget.charge(found(s,Query(s"SELECT $registryBytes $registered",Seq(g.profile)),kind)(_.getLong(1)))
    val (space,form,width) = found(s,Query(s"SELECT e.id,e.vector_form,(e.descriptor->>3)::integer $registered",Seq(g.profile)),kind) { r =>
      (r.getString(1),r.getString(2),r.getInt(3))
    }
    requireRead(width >= 1 && width <= ponygirls.retrieval.Vectors.maxDimensions,Refusal.InvalidRecord,kind)
    val legacy = "ch_search_chunks"
    val t = s.table(legacy)
    val old = one(s,Query(s"""SELECT ordinal,generation=? AND session_id=? AND revision=? AND profile=?,embedding IS NOT NULL
      FROM ONLY $t WHERE id=?""",Seq(id.origin,g.session,g.revision,g.profile,id.id))) { r =>
      requireRead(r.getBoolean(2),Refusal.InvalidPosting,kind)
      int(r,1) -> r.getBoolean(3)
    }
    val inline = found(s,Query(s"SELECT embedding IS NOT NULL FROM ONLY ${s.table(chunks)} WHERE id=?",Seq(id.id)),kind)(_.getBoolean(1))
    val send = vectorFunctions(s,kind)
    val vector = form match {
      case StoredVector.Piece.form =>
        val have = if (inline) vectorAt(s,kind,width,send,"vector_send",chunks,"id=?",Seq(id.id),budget,half=false) else VectorBits.Absent
        requireRead(have != VectorBits.Absent || (!held && old.isEmpty),Refusal.MissingLink,kind)
        have
      case StoredVector.Text.form =>
        requireRead(!inline && !old.exists(_._2),Refusal.InvalidRecord,kind)
        val text = try StoredVector.Text(space,width) catch { case NonFatal(_) => throw TransferFailure(Refusal.InvalidRecord,Some(kind)) }
        requireOrders(s,Vector(Ordered(text.pieces,Vector("chunk")),Ordered(text.vectors,Vector("owner","text_key"))))
        val ref = one(s,Query(s"SELECT owner=?,pg_catalog.encode(text_key,'hex') FROM ONLY ${s.table(text.pieces)} WHERE chunk=?",Seq(owner,id.id))) { r =>
          requireRead(r.getBoolean(1),Refusal.MissingLink,kind)
          r.getString(2)
        }
        ref match {
          case None =>
            requireRead(old.isEmpty && !held,Refusal.MissingLink,kind)
            VectorBits.Absent
          case Some(key) =>
            requireRead(StoredVector.key(chunk.text) == key,Refusal.MissingLink,kind)
            vectorAt(s,kind,width,send,"halfvec_send",text.vectors,"owner=? AND text_key=pg_catalog.decode(?,'hex')",Seq(owner,key),budget,half=true)
        }
      case _ => throw TransferFailure(Refusal.SourceLayout,Some(kind))
    }
    val evidence = old.map { (rank,present) =>
      val bits = if (form == StoredVector.Piece.form) {
        requireRead(present,Refusal.MissingLink,kind)
        vectorAt(s,kind,width,send,"vector_send",legacy,"id=?",Seq(id.id),budget,half=false)
      } else vector
      val nativeWords = s.table("ch_search_words")
      val chunkTable = s.table(chunks)
      val packed = found(s,Query(s"SELECT ${packedWordsBytes("words")} FROM ONLY $nativeWords WHERE id=?",Seq(id.id)),kind,Refusal.InvalidPosting)(_.getLong(1))
      budget.charge(packed)
      val passageWords = s"${identifier(s.schema)}.ch_passage_words"
      // Bound the text before either English tsvector production or portable folding/splitting.
      // Fold growth, postings map cells/boxed counts, sorting scratch and canonical posting bytes.
      val textBound = PostgresTransferFrozenBudget.multiply(kind,payload.charge,256L)
      PostgresTransferFrozenBudget.reserve(kind,textBound)
      val actual = one(s,Query(s"""SELECT w.generation=? AND w.session_id=? AND w.revision=? AND w.profile=? AND w.ordinal=?
        AND w.words=$passageWords(c.value) FROM ONLY $nativeWords w JOIN ONLY $chunkTable c ON c.id=w.id WHERE w.id=?""",
        Seq(g.id,g.session,g.revision,g.profile,id.ordinal,id.id)))(_.getBoolean(1))
      requireRead(actual.contains(true),Refusal.InvalidPosting,kind)
      val words = SearchWords.of(SearchWords.document(chunk)).groupMapReduce(identity)(_ => 1L)(_+_).iterator
        .map((word,count) => CountedWord(word,count)).toVector
      LegacySearch(rank,bits,PostingEvidence.fromWords(owner,g.session,IndexSubject.Publication(id.origin),id.id.toString,words))
    }
    (vector,evidence)
  }

  private def vectorFunctions(s: ReadSession,kind: Kind): String = identifier(found(s,Query("""SELECT n.nspname
    FROM pg_catalog.pg_extension e JOIN pg_catalog.pg_namespace n ON n.oid=e.extnamespace WHERE e.extname='vector'""",Seq.empty),kind,Refusal.SourceLayout)(_.getString(1)))

  private def vectorAt(s: ReadSession,kind: Kind,width: Int,namespace: String,send: String,relation: String,where: String,args: Seq[Sql.Param],budget: Budget,half: Boolean): VectorBits = {
    val t = s.table(relation)
    val expected = 4+(if (half) 2 else 4)*width
    val stored = found(s,Query(s"SELECT ${packedBytes("embedding")} FROM ONLY $t WHERE $where",args),kind)(_.getLong(1))
    budget.charge(stored+expected.toLong)
    val bytes = found(s,Query(s"SELECT $namespace.$send(embedding) FROM ONLY $t WHERE $where",args),kind)(_.getBytes(1))
    requireRead(bytes != null && bytes.length == expected,Refusal.InvalidRecord,kind)
    val in = ByteBuffer.wrap(bytes)
    requireRead(in.getShort().toInt == width && in.getShort() == 0,Refusal.InvalidRecord,kind)
    val words = Vector.fill(width) {
      val word = if (half) java.lang.Float.floatToRawIntBits(java.lang.Float.float16ToFloat(in.getShort())) else in.getInt()
      requireRead(java.lang.Float.isFinite(java.lang.Float.intBitsToFloat(word)),Refusal.InvalidRecord,kind)
      word
    }
    VectorBits.Present(width,words)
  }
}

private[chronicle] object PostgresFrozenTransferPublicationValues {
  final case class Material(value: Value, fields: Vector[PreparedField], json: Option[Json], charge: Long)

  private def identifier(value: String): String = "\"" + value.replace("\"","\"\"") + "\""

  def locator(k: Key): Locator = Locator(k.parts.map {
    case Part.Id(id) => Coordinate.Id(id)
    case Part.Num(number) => Coordinate.Number(number)
    case _ => throw TransferFailure(Refusal.InvalidRecord,Some(k.kind))
  })

  private def referenced(k: Key,field: ValueField,form: ValueForm,ref: ValueRef,grid: Grid)(inlineValue: => Value): (Value,Vector[PreparedField]) = {
    if (ref.length <= BlockBytes) inlineValue -> Vector.empty
    else Value.Blocked(form,ref) -> Vector(PreparedField(Entry(k,field,form,ref,locator(k)),grid))
  }
}

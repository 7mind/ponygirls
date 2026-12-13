package chronicle

import cats.effect.IO
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferRead.*
import PostgresTransferBlockSeam.*
import PostgresTransferRenderSeam.Renderer
import java.sql.ResultSet
import java.util.UUID

/** Block-aware readers for just the registry fields; the original inline-only caller is unchanged. */
private[chronicle] final class PostgresFrozenTransferRegistryBlocks(registry: PostgresFrozenTransferRegistry, renderer: Renderer) extends KindReader {
  val kinds: Set[Kind] = Set(Kind.Mutation,Kind.Space,Kind.Profile)
  // Retain at most one prior inline proof while each independently charged datum is rendered.
  private val MaxCandidates = 2

  private final case class Native(key: Key, row: (Value,io.circe.Json) => Record)
  private final case class Mapping(field: ValueField, column: String, meta: String, decode: ResultSet => Native)
  private def uuid(r: ResultSet,col: Int): UUID = r.getObject(col,classOf[UUID])
  private def mapping(kind: Kind): Mapping = kind match {
    case Kind.Mutation => Mapping(ValueField.Result,"result","owner,request_id,digest,token",r => {
      val owner = r.getString(1); val request = uuid(r,2); val digest = r.getString(3); val token = Option(uuid(r,4))
      Native(Key(kind,Vector(Part.Text(owner),Part.Id(request))),(value,_) => Record.Mutation(owner,request,digest,value,token))
    })
    case Kind.Space => Mapping(ValueField.Descriptor,"descriptor","id",r => {
      val id = r.getString(1)
      Native(Key(kind,Vector(Part.Text(id))),(value,json) => Record.Space(id,registry.blockSpaceWidth(id,json),value))
    })
    case Kind.Profile => Mapping(ValueField.Descriptor,"descriptor","profile,embedding_space,policy",r => {
      val id = r.getString(1); val space = r.getString(2); val policy = r.getString(3)
      Native(Key(kind,Vector(Part.Text(id))),(value,_) => Record.Profile(id,space,policy,value))
    })
    case _ => throw TransferFailure(Refusal.InvalidRecord,Some(kind))
  }
  private def locate(key: Key): Locator = Locator(key.parts.map {
    case Part.Text(t) => Coordinate.Text(t)
    case Part.Id(id) => Coordinate.Id(id)
    case _ => throw TransferFailure(Refusal.InvalidRecord,Some(key.kind))
  })
  private def datum(range: RowRange, column: String, parent: Key): Query = {
    val predicate = range.order.columns.map(name => s"$name=?").mkString(" AND ")
    Query(s"SELECT $column FROM ONLY ${range.table} WHERE $predicate",registry.blockParameters(parent))
  }

  def parents(s: PostgresTransferFence.ReadSession, frozen: Frozen, kind: Kind, after: Option[Cursor], bounds: Bounds): ParentPage = {
    val field = mapping(kind)
    val range = registry.blockOrderedRange(s,kind,after)
    val ask = math.min(bounds.records,MaxCandidates)
    val candidates = range.candidates(s.connection,ask)
    val (admitted,charge) = admit(kind,candidates,NativeBytes)
    val metadata = if (admitted.isEmpty) Nil else {
      val q = range.copy(columns=field.meta).payload(admitted.size)
      Sql.rows(s.connection,q.sql,q.args*)(field.decode)
    }
    requireRead(metadata.size == admitted.size,Refusal.SourceChanged,kind)
    val rows = Vector.newBuilder[Record]
    val entries = Vector.newBuilder[PreparedField]
    val it = metadata.iterator
    var count = 0; var framed = 0L; var full = false
    while (!full && it.hasNext) {
      val row = it.next()
      val result = try {
        val durable = renderer.admit(s,kind,datum(range,field.column,row.key)).prove()
        val blocked = durable.ref.length > BlockBytes
        val value = if (blocked) Value.Blocked(ValueForm.SemanticJson,durable.ref) else Value.SemanticJson(durable.json)
        val record = row.row(value,durable.json)
        val bytes = encode(record).size.toLong
        Some((record,bytes,Option.when(blocked)(PreparedField(Entry(row.key,field.field,ValueForm.SemanticJson,durable.ref,locate(row.key)),Grid.Datum))))
      } catch { case e: TransferFailure if e.code == Refusal.Limit && count > 0 => None }
      result match {
        case Some((row,bytes,entry)) if bytes <= bounds.bytes-framed =>
          rows += row; entry.foreach(entries += _); count += 1; framed += bytes
        case _ =>
          requireRead(count > 0,Refusal.Limit,kind)
          full = true
      }
    }
    val records = rows.result()
    val snap = ExportWitness.Source(frozen).snapshot
    val next = Option.when(count < candidates.size || candidates.size == ask)(Cursor(kind,snap,CursorPosition.Keyset(key(records.last))))
    val p = Page(records,next)
    p.check(kind,after,snap,bounds)
    ParentPage(ReadPage(p,candidates.size,charge,framed),entries.result())
  }

  def block(s: PostgresTransferFence.ReadSession, entry: Entry, window: Window): Bytes = {
    val kind = entry.parent.kind
    val field = mapping(kind)
    requireRead(entry.field == field.field && entry.form == ValueForm.SemanticJson && entry.locator == locate(entry.parent),Refusal.InvalidRecord,kind)
    val offset = window match {
      case Window.Datum(at) => at
      case _ => throw TransferFailure(Refusal.InvalidBytes,Some(kind))
    }
    val range = registry.blockOrderedRange(s,kind,None)
    renderer.admit(s,kind,datum(range,field.column,entry.parent)).window(entry.ref,offset)
  }
}

private[chronicle] object PostgresFrozenTransferRegistryBlocks {
  def parentPage(fence: PostgresTransferFence, directory: Directory, reader: KindReader, kind: Kind,
    after: Option[Cursor], bounds: Bounds): IO[ReadPage] = fence.readFrozen(directory.frozen) { s =>
    val got = reader.parents(s,directory.frozen,kind,after,bounds)
    directory.record(kind,after,bounds,got)
    got.read
  }
}

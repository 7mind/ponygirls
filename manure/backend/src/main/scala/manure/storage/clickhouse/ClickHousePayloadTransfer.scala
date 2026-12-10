package manure.storage.clickhouse

import cats.effect.IO
import manure.*
import manure.storage.*
import ponygirls.clickhouse.*

private[clickhouse] object ClickHousePayloadTransfer:
  import ClickHousePayloads.*
  import ClickHousePayloadIndex as Inventory
  require(PieceBytes == PayloadTransfer.PageBytes,"payload transfer pages must align to ClickHouse pieces")

  def occupied(view: ReadView): Boolean = ClickHousePayloadLease.placement(view).nonEmpty ||
    Vector(Root,Data,Retired,Inventory.Kind,ClickHousePayloadLease.Kind).exists(kind => view.range(KeyRange(kind,"",None,1,false)).nonEmpty)

  // A standalone staged table can exist without a control log. Only a table with no bytes may be reused
  // after interrupted physical preparation; a recognized pending marker bypasses this empty-store probe.
  def unnamedBytes(settings: StoreConfig.ClickHouse): IO[Boolean] = IO.blocking {
    val config = EngineConfig.production(settings.endpoint)
    scala.util.Using.resource(HttpWire(settings.endpoint,config.connectTimeout,config.maxAnswerBytes)) { wire =>
      val client = new ClickHouseClient(wire,settings.endpoint.database,config.statements,() => java.util.UUID.randomUUID().toString)
      def probe(sql: String): Vector[Long] = client.rows(Statement(sql + " FORMAT JSONEachRow",Nil,Nil,Payload.Alone))(_.whole("n")) match
        case Answer.Done(rows) => rows
        case Answer.Failed(_,exception) => throw ClickHouseFailure(ClickHouseFailure.Kind.Unavailable,exception)
        case _ => throw ClickHouseFailure(ClickHouseFailure.Kind.Unavailable)
      val table = Table.name
      probe(s"SELECT count() AS n FROM system.tables WHERE database=currentDatabase() AND name='$table'") match
        case Vector(0L) => false
        case Vector(1L) => probe(s"SELECT 1 AS n FROM $table LIMIT 1").nonEmpty
        case _ => throw TransferFailure.Invalid
    }
  }

  def take(view: WriteView,change: PayloadChange): Unit = change match
    case PayloadChange.Tree(a) =>
      if view.get(Root,a.id).nonEmpty then throw TransferFailure.Changed
      val v = SecretCodec.artifactId()
      val live = a.state == UploadState.Ready
      val slot = Inventory.append(view,Inventory.Roots,a.id)
      view.put(Row(Root,a.id,"",Columns.empty.copy(s1=if live then "" else v,s2=if live then v else "",n1=slot)))
      // Publication keeps this product row in a live version too. It is the only inventory key of an empty tree.
      val shape = v + "/manifest"
      val index = new Inventory.NewData(view,v)
      index.add(shape)
      view.put(Row(Data,shape,SecretCodec.sha256(a.manifestJson),Columns.empty))
      index.seal()
    case PayloadChange.Entry(artifact,node) =>
      val v = importedVersion(view,artifact)
      val key = entry(v,node.path)
      if findEntry(view,v,node.path).nonEmpty then throw TransferFailure.Changed
      val index = new Inventory.NewData(view,v)
      index.add(key)
      val size = if node.directory then Directory else node.size.getOrElse(Unwritten)
      if size > 0 then putFile(view,node.path,File(v,SecretCodec.artifactId(),size,0L))
      else view.put(entryRow(v,node.path,size))
      index.seal()
    case PayloadChange.Block(artifact,path,offset,bytes) =>
      val v = importedVersion(view,artifact)
      val f = findEntry(view,v,path).flatMap(file(v,_)).getOrElse(throw TransferFailure.Changed)
      if offset < 0 || offset >= f.size || offset % PieceBytes != 0 || f.id.isEmpty ||
        bytes.length != (f.size-offset).min(PieceBytes.toLong) then throw TransferFailure.Invalid
      // Omit all-zero pages and the zero suffix of a reblocked page. A missing piece reads as logical zeroes.
      val end = bytes.lastIndexWhere(_ != 0) + 1
      if end > 0 then
        val index = new Inventory.NewData(view,v)
        record(view,index,f,Vector((offset/PieceBytes) -> (if end == bytes.length then bytes else bytes.take(end))))
        index.seal()
    case PayloadChange.End => ()

  private def importedVersion(view: ReadView,artifact: String): String =
    val root = view.get(Root,artifact)
    (version(root,false),version(root,true)) match
      case (Some(v),None) => v
      case (None,Some(v)) => v
      case _ => throw TransferFailure.Changed

  def tree(engine: ClickHouseEngine,head: Long,a: Artifact): IO[PayloadTree] =
    def atHead[A](work: ReadView => A): IO[A] = engine.read { view =>
      if view.head != head then throw TransferFailure.Changed
      work(view)
    }.adaptError {
      case _: DomainError | _: IllegalArgumentException => TransferFailure.Differs
    }
    val live = a.state == UploadState.Ready
    atHead { view =>
      val root = view.get(Root,a.id)
      if version(root,!live).nonEmpty || a.state == UploadState.Publishing then throw TransferFailure.Differs
      version(root,live).getOrElse(throw TransferFailure.Differs)
    }.map { v =>
      new PayloadTree:
        private val prefix = ClickHousePayloads.entry(v,"")
        private def node(row: Row): PayloadNode =
          val size = row.columns.n1
          if size < Directory then throw TransferFailure.Differs
          PayloadNode(row.key.stripPrefix(prefix),size == Directory,Option.when(size >= 0)(size),row.columns.s2)
        def entries(after: Option[PayloadNode]): IO[Vector[PayloadNode]] = atHead { view =>
          view.range(KeyRange(Data,prefix,after.map(p => prefix + p.path),PayloadTransfer.EntryPage,false)).map(node)
        }
        def entry(path: String): IO[PayloadNode] = atHead(view => findEntry(view,v,path).map(node).getOrElse(throw TransferFailure.Differs))
        def read(node: PayloadNode,offset: Long,length: Int): IO[Array[Byte]] = atHead { view =>
          val f = findEntry(view,v,node.path).flatMap(file(v,_)).getOrElse(throw TransferFailure.Differs)
          val bytes = new Array[Byte](length)
          copyInto(load(view,f,indices(offset,length)),offset,bytes,0,length)
          bytes
        }
    }

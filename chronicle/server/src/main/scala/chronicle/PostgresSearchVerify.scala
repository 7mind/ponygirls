package chronicle

import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.UUID
import ponygirls.retrieval.{AdmissionEdge,RetrievalError,RetrievalReads,RetrievalUnit,UnavailableReason}
import ponygirls.retrieval.postgres.{ManifestTransferReverse,ManifestTransferSearch}

private[chronicle] final class PostgresSearchVerify(db: Database,fill: SearchFill) extends SearchVerify.Lane {
  import SearchVerify.*

  def preflight(): Unit = fill.preflight()
  def read[A](work: Reading => A): A = db.searchUnits.readForFill { (c,pieces,heads) =>
    work(new Reading {
      val publication: PublicationPieces = new PostgresPublicationPieces(c)
      def sources(after: Option[UUID]): List[SearchFill.Source] = SearchFill.readSources(c,after)
      def source(id: UUID): Option[SearchFill.Source] = PostgresSearchVerify.source(c,id)
      def headDiffers(row: SearchFill.Source): Boolean = SearchFill.differs(row,pieces,heads)
      def expected(row: SearchFill.Source): PiecesFill.Expectation = {
        val entrance=new PostgresPiecesFill(db,row.id).entrance(c,publication,pieces)
        PiecesFill.expected(row.id,entrance.authority,RetrievalUnit.MaxManifestPieces)
      }
      def index(namespace: Namespace): RetrievalReads = namespace match {
        case Namespace.Heads => heads
        case Namespace.Pieces => pieces
      }
      def enabled(after: Option[String],limit: Int): Vector[String] = {
        val key="convert_to(id,'UTF8')"
        val seek=after.fold("")(_ => s" AND (sha256($key),$key)>(sha256(convert_to(?,'UTF8')),convert_to(?,'UTF8'))")
        val args: List[Sql.Param]=after.toList.flatMap(id => List(id,id)) :+ limit
        Sql.rows(c,s"SELECT id FROM ch_users WHERE enabled$seek ORDER BY sha256($key),$key LIMIT ?",args*)(_.getString(1)).toVector
      }
      def memberships(after: Option[AdmissionEdge],limit: Int): Vector[AdmissionEdge] = {
        val key="convert_to(user_id,'UTF8')"
        val group="convert_to(group_id::text,'UTF8')"
        val seek=after.fold("")(_ => s" WHERE (sha256($key),$key,$group)>(sha256(convert_to(?,'UTF8')),convert_to(?,'UTF8'),convert_to(?,'UTF8'))")
        val args: List[Sql.Param]=after.toList.flatMap(e => List(e.account,e.account,e.group)) :+ limit
        Sql.rows(c,s"SELECT user_id,group_id::text FROM ch_members$seek ORDER BY sha256($key),$key,$group LIMIT ?",args*)(
          r => AdmissionEdge(r.getString(1),r.getString(2))).toVector
      }
    })
  }

  private val rawOrder: Ordering[String] = (left,right) =>
    java.util.Arrays.compareUnsigned(left.getBytes(UTF_8),right.getBytes(UTF_8))
  override def edgeOrder: Ordering[AdmissionEdge] = Ordering.Tuple2(using accountOrder,rawOrder).on(a => (a.account,a.group))

  // Match the PostgreSQL adapter's admission cursor (bytewise SHA-256, then raw UTF-8).
  val accountOrder: Ordering[String] = (left,right) => {
    val a=left.getBytes(UTF_8)
    val b=right.getBytes(UTF_8)
    val sha=MessageDigest.getInstance("SHA-256")
    val byHash=java.util.Arrays.compareUnsigned(sha.digest(a),sha.digest(b))
    if(byHash==0) java.util.Arrays.compareUnsigned(a,b) else byHash
  }
}

private[chronicle] object PostgresSearchVerify {
  /** What one page of stored ranges may cost: the reverse reader debits its statements and buffers here, a page is at most
    * MaxPage ranges, and one read holds only that page. A read past either bound is refused, which the verifier reports as unproved. */
  val RangeRows=64L
  val RangeBytes=1L<<20
  private final class PageBudget extends ManifestTransferSearch.Charge {
    private var rows=0L; private var bytes=0L
    def visit(maxRows: Int): Unit = { rows+=maxRows; if(rows>RangeRows) throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded) }
    def allocate(size: Long): Unit = { bytes+=size; if(bytes>RangeBytes) throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded) }
  }
  private def source(c: java.sql.Connection,id: UUID): Option[SearchFill.Source] = Sql.one(c,
    "SELECT owner,source_key,revision,tombstone,published FROM ch_sources WHERE id=?",id) { r =>
    SearchFill.Source(id,r.getString(1),r.getString(2),r.getInt(3),r.getBoolean(4),PostgresPublicationPieces.uuid(r,5))
  }

  private def verifiedJournal(c: java.sql.Connection,id: UUID,index: RetrievalReads): HeldRestoreJournal.Reader = {
    val journal=new PostgresHeldRestoreJournal(c,id,() => { index.layout; () })
    new HeldRestoreJournal.Reader {
      def current: Option[HeldRestoreJournal.Row] = {
        val row=journal.current
        val physical=Sql.one(c,"""SELECT attempt,epoch,version,stage_id FROM ch_held_restore_preparation
          WHERE session_id=? ORDER BY ordinal DESC LIMIT 1""",id) { r =>
          (r.getObject(1,classOf[UUID]),r.getLong(2),r.getString(3),Option(r.getString(4)))
        }
        val expected=row.map { r =>
          if(r.cursor.session!=id) throw new HeldSearchVerify.InconsistentJournal
          val target=r.effective.target
          (r.cursor.attempt,target.incarnation.epoch,target.version,r.stage.map(_.stage.id))
        }
        if(physical!=expected) throw new HeldSearchVerify.InconsistentJournal
        row
      }
      // The verifier only seeks the current row's token, checked above in this repeatable read.
      // The unique (session_id, epoch, version) live-anchor key rules out a different winning row.
      def anchor(life: ponygirls.retrieval.Incarnation,version: String): Option[ponygirls.retrieval.StageToken] = journal.anchor(life,version)
    }
  }

  def held(db: Database): HeldSearchVerify.Lane = new HeldSearchVerify.Lane {
    def read[A](step: HeldSearchVerify.Step)(work: HeldSearchVerify.Reading => A): A = db.searchUnits.readForFill { (c,pieces,_) =>
      val publication=new PostgresPublicationPieces(c)
      publication.lockTables()
      val history=new PostgresPiecesPreparation(c)
      val proof=new PostgresHeldPiecesProof(db)
      work(new HeldSearchVerify.Reading {
        def index: RetrievalReads = pieces
        override def ranges(token: String,after: Option[HeldSearchVerify.StoredRange],limit: Int): Option[Vector[HeldSearchVerify.StoredRange]] = {
          val schema=Sql.one(c,"SELECT current_schema()")(_.getString(1)).get
          val reader=new ManifestTransferReverse.Reader(c,name => "\""+schema.replace("\"","\"\"")+"\".\""+name+"\"",new PostgresSearchVerify.PageBudget)
          Some(reader.rangesForToken(SessionProjection.piecesNamespace,token,after.map(_.seek.asInstanceOf[ManifestTransferReverse.Cursor[Int]]),
            limit.min(ManifestTransferReverse.MaxPage)).map(r => HeldSearchVerify.StoredRange(r.at.key,r.count,r.at)))
        }
        def sources(after: Option[UUID]): List[SearchFill.Source] = SearchFill.readSources(c,after)
        def source(id: UUID): Option[SearchFill.Source] = PostgresSearchVerify.source(c,id)
        def ordinary(key: PiecesPreparationJournal.Key): Vector[PiecesPreparationJournal.Attempt] = history.history(key)
        def publicationOf(row: SearchFill.Source): Option[PiecesFill.Publication] =
          new PostgresPiecesFill(db,row.id).entrance(c,publication,pieces).publication
        def borrow[A](id: UUID)(use: (HeldPiecesWork.View,HeldRestoreJournal.Reader) => A): A =
          proof.joinedVerifyView(c,id,pieces)(use(_,verifiedJournal(c,id,pieces)))
      })
    }
  }
}
